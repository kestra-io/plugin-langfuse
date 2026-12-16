package io.kestra.plugin.langfuse;

import io.kestra.core.models.tasks.common.FetchType;
import io.kestra.core.runners.RunContext;
import io.kestra.core.serializers.FileSerde;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Accumulates rows according to a {@link FetchType} and builds the matching {@link FetchOutput}. */
public final class FetchCollector implements Closeable {
    private final RunContext runContext;
    private final FetchType fetchType;
    private final List<Map<String, Object>> rows = new ArrayList<>();
    private final File tempFile;
    private final BufferedOutputStream stream;
    private long size;

    public FetchCollector(RunContext runContext, FetchType fetchType) throws IOException {
        this.runContext = runContext;
        this.fetchType = fetchType;
        if (fetchType == FetchType.STORE) {
            this.tempFile = runContext.workingDir().createTempFile(".ion").toFile();
            this.stream = new BufferedOutputStream(new FileOutputStream(tempFile), FileSerde.BUFFER_SIZE);
        } else {
            this.tempFile = null;
            this.stream = null;
        }
    }

    public void add(Map<String, Object> row) {
        try {
            switch (fetchType) {
                case FETCH_ONE -> {
                    if (rows.isEmpty()) {
                        rows.add(row);
                        size++;
                    }
                }
                case FETCH -> {
                    rows.add(row);
                    size++;
                }
                case STORE -> {
                    FileSerde.write(stream, row);
                    size++;
                }
                case NONE -> size++;
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to write Langfuse rows to internal storage: " + e.getMessage(), e);
        }
    }

    public FetchOutput output() throws IOException {
        var builder = FetchOutput.builder().size(size);
        switch (fetchType) {
            case FETCH_ONE -> builder.row(rows.isEmpty() ? null : rows.getFirst());
            case FETCH -> builder.rows(rows);
            case STORE -> {
                stream.flush();
                builder.uri(runContext.storage().putFile(tempFile));
            }
            case NONE -> { }
        }
        return builder.build();
    }

    @Override
    public void close() throws IOException {
        if (stream != null) {
            stream.close();
        }
    }
}

package ai.epic.guilds;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** A logger for tests that keeps its entries instead of printing them. Any thread may log. */
public final class RecordedLog extends Handler {
    private final Logger logger = Logger.getAnonymousLogger();
    private final List<LogRecord> entries = new CopyOnWriteArrayList<>();

    public RecordedLog() {
        logger.setUseParentHandlers(false);
        logger.addHandler(this);
    }

    /** What the code under test logs to. */
    public Logger logger() {
        return logger;
    }

    public List<LogRecord> entries() {
        return List.copyOf(entries);
    }

    /** The messages of this level, in order. */
    public List<String> messages(Level level) {
        return entries.stream().filter(entry -> entry.getLevel().equals(level)).map(LogRecord::getMessage).toList();
    }

    @Override
    public void publish(LogRecord entry) {
        entries.add(entry);
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
    }
}

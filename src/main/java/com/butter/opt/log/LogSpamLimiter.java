package com.butter.opt.log;

import com.butter.core.ButterClientMod;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.apache.logging.log4j.message.Message;

/**
 * In big modpacks some mods log the same warning or exception every tick or frame (a missing texture, a failed lookup,
 * a caught exception with its stack trace). Formatting and writing that costs time on the thread that logs it and
 * fills the log. Per minute, each message pattern (logger, level, format, without its arguments) gets
 * {@link #ALLOWED_PER_MINUTE} lines; later copies are dropped, and once a minute one line says how many were dropped
 * and which pattern. FATAL is never dropped. Installed once at start; turning it off takes effect on restart.
 */
public final class LogSpamLimiter extends AbstractFilter {
	private static final int ALLOWED_PER_MINUTE = 20;
	private static final long WINDOW_NANOS = 60_000_000_000L;
	private static final int MAX_PATTERNS = 4096;

	private final Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();
	private volatile long windowStart = System.nanoTime();
	private volatile boolean reporting;

	private LogSpamLimiter() {
		super(Filter.Result.NEUTRAL, Filter.Result.NEUTRAL);
	}

	public static void install() {
		try {
			LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
			ctx.getConfiguration().addFilter(new LogSpamLimiter());
			ctx.updateLoggers();
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Log spam limiter not installed.", t);
		}
	}

	private Filter.Result check(String loggerName, Level level, String format) {
		if (level == null || format == null || reporting || level.isMoreSpecificThan(Level.FATAL)) {
			return Filter.Result.NEUTRAL;
		}
		long now = System.nanoTime();
		if (now - windowStart > WINDOW_NANOS) {
			rollWindow(now);
		}
		String key = loggerName + '|' + level.name() + '|' + format;
		AtomicInteger n = counts.get(key);
		if (n == null) {
			if (counts.size() >= MAX_PATTERNS) {
				return Filter.Result.NEUTRAL;
			}
			n = counts.computeIfAbsent(key, k -> new AtomicInteger());
		}
		return n.incrementAndGet() > ALLOWED_PER_MINUTE ? Filter.Result.DENY : Filter.Result.NEUTRAL;
	}

	private synchronized void rollWindow(long now) {
		if (now - windowStart <= WINDOW_NANOS) {
			return;
		}
		windowStart = now;
		int dropped = 0;
		String worst = null;
		int worstCount = 0;
		for (Map.Entry<String, AtomicInteger> e : counts.entrySet()) {
			int over = e.getValue().get() - ALLOWED_PER_MINUTE;
			if (over > 0) {
				dropped += over;
				if (over > worstCount) {
					worstCount = over;
					worst = e.getKey();
				}
			}
		}
		counts.clear();
		if (dropped > 0) {
			reporting = true;
			try {
				String shown = worst.length() > 200 ? worst.substring(0, 200) + "..." : worst;
				ButterClientMod.LOGGER.info("[Butter] Dropped {} repeated log lines in the last minute; most repeated: {} ({} dropped)",
					dropped, shown, worstCount);
			} finally {
				reporting = false;
			}
		}
	}

	/** Only for calls that would be logged at all: disabled levels cost nothing extra. */
	private static boolean enabled(Logger logger, Level level) {
		return logger != null && level != null && logger.getLevel() != null && level.intLevel() <= logger.getLevel().intLevel();
	}

	@Override
	public Filter.Result filter(Logger logger, Level level, Marker marker, String msg, Object... params) {
		return enabled(logger, level) ? check(logger.getName(), level, msg) : Filter.Result.NEUTRAL;
	}

	@Override
	public Filter.Result filter(Logger logger, Level level, Marker marker, Object msg, Throwable t) {
		return enabled(logger, level) && msg != null ? check(logger.getName(), level, String.valueOf(msg)) : Filter.Result.NEUTRAL;
	}

	@Override
	public Filter.Result filter(Logger logger, Level level, Marker marker, Message msg, Throwable t) {
		return enabled(logger, level) && msg != null ? check(logger.getName(), level, msg.getFormat()) : Filter.Result.NEUTRAL;
	}

	@Override
	public Filter.Result filter(LogEvent event) {
		Message msg = event.getMessage();
		return msg != null ? check(event.getLoggerName(), event.getLevel(), msg.getFormat()) : Filter.Result.NEUTRAL;
	}
}

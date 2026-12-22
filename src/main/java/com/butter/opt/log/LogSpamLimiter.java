package com.butter.opt.log;

import com.butter.core.ButterClientMod;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.gui.components.ChatComponent;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.apache.logging.log4j.message.Message;
import org.apache.logging.log4j.message.ParameterizedMessage;

/**
 * In big modpacks some mods log the same warning or exception every tick or frame (a missing texture, a failed lookup,
 * a caught exception with its stack trace). Writing that costs time on the thread that logs it and fills the log. Per
 * minute, the same line is written {@link #SAME_PER_MINUTE} times, and lines that differ only in their values (a
 * position, a counter) {@link #ALIKE_PER_MINUTE} times. The rest is dropped, and once a minute one line says how many
 * were dropped and which. Lines that share nothing but a bare {@code "[{}]: {}"} (everything printed through
 * {@code System.out}) are not alike. Chat and FATAL are never dropped. Installed once at start; turning it off takes
 * effect on restart.
 */
public final class LogSpamLimiter extends AbstractFilter {
	private static final int SAME_PER_MINUTE = 20;
	private static final int ALIKE_PER_MINUTE = 200;
	private static final long WINDOW_NANOS = 60_000_000_000L;
	private static final int MAX_LINES = 4096;
	private static final int MAX_KEY_LENGTH = 400;
	/** Letters of its own from which a format says what its lines are about. */
	private static final int OWN_LETTERS = 10;
	private static final String CHAT_LOGGER = ChatComponent.class.getName();

	private final Map<String, AtomicInteger> same = new ConcurrentHashMap<>();
	private final Map<String, AtomicInteger> alike = new ConcurrentHashMap<>();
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

	/** Only calls that would be logged at all are looked at: disabled levels cost nothing extra. */
	private boolean isWatched(Logger logger, Level level) {
		return logger != null && level != null && !reporting && !level.isMoreSpecificThan(Level.FATAL)
			&& logger.getLevel() != null && level.intLevel() <= logger.getLevel().intLevel()
			&& !CHAT_LOGGER.equals(logger.getName());
	}

	private boolean isSpam(Logger logger, Level level, String format, String text, Throwable thrown) {
		if (format == null || text == null) {
			return false;
		}
		long now = System.nanoTime();
		if (now - windowStart > WINDOW_NANOS) {
			rollWindow(now);
		}
		String source = logger.getName() + '|' + level.name() + '|';
		String line = source + shorten(text);
		if (count(same, thrown == null ? line : line + '|' + thrown.getClass().getName()) > SAME_PER_MINUTE) {
			return true;
		}
		return !text.equals(format) && hasOwnWords(format) && count(alike, source + shorten(format)) > ALIKE_PER_MINUTE;
	}

	private static int count(Map<String, AtomicInteger> counts, String key) {
		AtomicInteger n = counts.get(key);
		if (n == null) {
			if (counts.size() >= MAX_LINES) {
				return 0;
			}
			n = counts.computeIfAbsent(key, k -> new AtomicInteger());
		}
		return n.incrementAndGet();
	}

	/** Whether a format has words besides its values and a {@code [name]} in front. */
	private static boolean hasOwnWords(String format) {
		int from = format.startsWith("[") ? format.indexOf(']') + 1 : 0;
		int letters = 0;
		for (int i = from; i < format.length() && letters < OWN_LETTERS; i++) {
			if (Character.isLetter(format.charAt(i))) {
				letters++;
			}
		}
		return letters >= OWN_LETTERS;
	}

	private static String shorten(String text) {
		return text.length() <= MAX_KEY_LENGTH ? text : text.substring(0, MAX_KEY_LENGTH) + "... #" + text.hashCode();
	}

	private synchronized void rollWindow(long now) {
		if (now - windowStart <= WINDOW_NANOS) {
			return;
		}
		windowStart = now;
		int dropped = 0;
		String worst = null;
		int worstCount = 0;
		for (int pass = 0; pass < 2; pass++) {
			Map<String, AtomicInteger> counts = pass == 0 ? same : alike;
			int allowed = pass == 0 ? SAME_PER_MINUTE : ALIKE_PER_MINUTE;
			for (Map.Entry<String, AtomicInteger> e : counts.entrySet()) {
				int over = e.getValue().get() - allowed;
				if (over > 0) {
					dropped += over;
					if (over > worstCount) {
						worstCount = over;
						worst = e.getKey();
					}
				}
			}
			counts.clear();
		}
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

	@Override
	public Filter.Result filter(Logger logger, Level level, Marker marker, String msg, Object... params) {
		if (!isWatched(logger, level)) {
			return Filter.Result.NEUTRAL;
		}
		try {
			boolean values = params != null && params.length > 0;
			Throwable thrown = values && params[params.length - 1] instanceof Throwable t ? t : null;
			return result(isSpam(logger, level, msg, values ? ParameterizedMessage.format(msg, params) : msg, thrown));
		} catch (Throwable t) {
			return Filter.Result.NEUTRAL; // a value that fails to turn into text is the logger's to report
		}
	}

	@Override
	public Filter.Result filter(Logger logger, Level level, Marker marker, Object msg, Throwable t) {
		if (msg == null || !isWatched(logger, level)) {
			return Filter.Result.NEUTRAL;
		}
		try {
			String text = msg.toString();
			return result(isSpam(logger, level, text, text, t));
		} catch (Throwable broken) {
			return Filter.Result.NEUTRAL;
		}
	}

	@Override
	public Filter.Result filter(Logger logger, Level level, Marker marker, Message msg, Throwable t) {
		if (msg == null || !isWatched(logger, level)) {
			return Filter.Result.NEUTRAL;
		}
		try {
			return result(isSpam(logger, level, msg.getFormat(), msg.getFormattedMessage(), t));
		} catch (Throwable broken) {
			return Filter.Result.NEUTRAL;
		}
	}

	private static Filter.Result result(boolean spam) {
		return spam ? Filter.Result.DENY : Filter.Result.NEUTRAL;
	}
}

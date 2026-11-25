package dev.docquery.api.chat;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects an answer that has started looping: small models sometimes repeat a line, a heading or a
 * paragraph until the token limit ("Facts supplémentaires" over and over). Checked while the answer
 * streams, so the model call is stopped as soon as the loop is clear, and the repeated part is cut off.
 * <p>
 * A unit is a line, or, inside a long line, a sentence. Units are compared without case, citation markers,
 * list bullets, Markdown and punctuation. The answer is looping when a unit of at least
 * {@value #MIN_UNIT_CHARACTERS} characters occurs {@value #MAX_OCCURRENCES} times, or a paragraph of at
 * least {@value #MIN_PARAGRAPH_CHARACTERS} characters occurs twice. Grounded answers repeat neither:
 * every fact is stated once, with its citation.
 */
final class RepetitionGuard {

	static final int MIN_UNIT_CHARACTERS = 8;

	static final int MAX_OCCURRENCES = 3;

	static final int MIN_PARAGRAPH_CHARACTERS = 60;

	private static final Pattern UNIT = Pattern.compile("[^\\n.!?]+(?:[.!?]+|\\n|$)");

	private static final Pattern PARAGRAPH = Pattern.compile("(?s)(.+?)(?:\\n\\s*\\n|$)");

	private static final Pattern NOISE = Pattern.compile("\\[\\d+(?:\\s*,\\s*\\d+)*]|[*_`#>]|^\\s*(?:[-•]|\\d+[.)])\\s+");

	private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

	private RepetitionGuard() {
	}

	/**
	 * @return where the repetition starts (the answer should be cut there), or empty while the answer is
	 * not looping. Only complete units are judged: the text after the last line or sentence end is
	 * still being written.
	 */
	static OptionalInt loopStart(String answer) {
		OptionalInt paragraph = repeatedParagraph(answer);
		OptionalInt unit = repeatedUnit(answer);
		if (paragraph.isPresent() && unit.isPresent()) {
			return OptionalInt.of(Math.min(paragraph.getAsInt(), unit.getAsInt()));
		}
		return paragraph.isPresent() ? paragraph : unit;
	}

	private static OptionalInt repeatedUnit(String answer) {
		Map<String, Integer> seen = new HashMap<>();
		Matcher matcher = UNIT.matcher(answer);
		while (matcher.find()) {
			boolean complete = matcher.end() < answer.length() || answer.endsWith("\n");
			String key = normalize(matcher.group());
			if (!complete || key.length() < MIN_UNIT_CHARACTERS) {
				continue;
			}
			int count = seen.merge(key, 1, Integer::sum);
			if (count == 2) {
				// Keep the first occurrence; cut at the second.
				seen.put(key + "\u0000start", matcher.start());
			}
			if (count >= MAX_OCCURRENCES) {
				return OptionalInt.of(seen.get(key + "\u0000start"));
			}
		}
		return OptionalInt.empty();
	}

	private static OptionalInt repeatedParagraph(String answer) {
		Map<String, Boolean> seen = new HashMap<>();
		Matcher matcher = PARAGRAPH.matcher(answer);
		while (matcher.find()) {
			if (matcher.end() == answer.length() && !answer.endsWith("\n\n")) {
				break;
			}
			String key = normalize(matcher.group(1));
			if (key.length() >= MIN_PARAGRAPH_CHARACTERS && seen.putIfAbsent(key, true) != null) {
				return OptionalInt.of(matcher.start());
			}
		}
		return OptionalInt.empty();
	}

	static String normalize(String text) {
		String plain = NOISE.matcher(text.strip()).replaceAll(" ");
		return NON_WORD.matcher(plain.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
	}

}

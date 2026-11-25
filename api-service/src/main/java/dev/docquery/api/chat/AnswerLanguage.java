package dev.docquery.api.chat;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The language a question is written in, so every turn's reminder can name it: "Answer in English".
 * Without that, a small model drifts into the language of the sources or of its own earlier answers (an
 * English follow-up about a French CV got a French answer). Function words decide; a question too short
 * or too mixed to tell is left to the generic rule ("the language of this question").
 */
enum AnswerLanguage {

	ENGLISH("English", "the", "is", "are", "was", "what", "how", "many", "much", "does", "did", "do", "who", "which",
			"when", "where", "why", "can", "could", "would", "should", "his", "her", "has", "have", "of", "in", "and",
			"for", "with", "this", "that", "it", "he", "she", "they", "you", "my", "to", "a", "an", "years", "long"),

	FRENCH("French", "le", "la", "les", "un", "une", "des", "du", "de", "est", "sont", "quel", "quelle", "quels",
			"quelles", "combien", "comment", "pourquoi", "où", "qui", "que", "qu", "quoi", "a", "il", "elle", "ils",
			"elles", "son", "sa", "ses", "et", "pour", "avec", "dans", "ce", "cette", "ces", "au", "aux", "ans",
			"années", "peut", "est-ce", "serait", "vous", "je", "mon", "ma", "pas"),

	SPANISH("Spanish", "el", "la", "los", "las", "un", "una", "es", "son", "qué", "cuál", "cuántos", "cuántas", "cómo",
			"por", "dónde", "quién", "y", "con", "para", "del", "su", "sus", "años", "tiene", "puede"),

	GERMAN("German", "der", "die", "das", "ein", "eine", "ist", "sind", "was", "wie", "viele", "wer", "wo", "warum",
			"und", "mit", "für", "von", "hat", "haben", "kann", "sein", "seine", "ihre", "jahre", "nicht");

	/** At least this many function words, and this many more than the runner-up, to name a language. */
	static final int MIN_HITS = 2;

	private static final Pattern WORD = Pattern.compile("[\\p{L}'-]+");

	private final String displayName;

	private final Set<String> words;

	AnswerLanguage(String displayName, String... words) {
		this.displayName = displayName;
		this.words = Set.of(words);
	}

	String displayName() {
		return this.displayName;
	}

	static Optional<AnswerLanguage> of(String question) {
		int[] hits = new int[values().length];
		Matcher matcher = WORD.matcher(question.toLowerCase(Locale.ROOT).replace('’', '\''));
		while (matcher.find()) {
			for (String word : matcher.group().split("'")) {
				for (AnswerLanguage language : values()) {
					if (language.words.contains(word)) {
						hits[language.ordinal()]++;
					}
				}
			}
		}
		AnswerLanguage[] ranked = Arrays.stream(values())
			.sorted(Comparator.comparingInt((AnswerLanguage l) -> hits[l.ordinal()]).reversed())
			.toArray(AnswerLanguage[]::new);
		int best = hits[ranked[0].ordinal()];
		int second = hits[ranked[1].ordinal()];
		return (best >= MIN_HITS && best > second) ? Optional.of(ranked[0]) : Optional.empty();
	}

}

package dev.docquery.api.chat;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds figures in an answer that its cited passages do not contain: a model that calculates instead of
 * quoting writes "1 an au Ministère" for "2023 – Présent", or "stagiaire pendant 6 mois" for "Juil. 2023 –
 * Sept. 2023". The chat shows a "verify this figure" hint for them; nothing is blocked, since a correct
 * figure can be phrased differently from the source.
 * <p>
 * A figure is a number with a unit ("6 mois", "3 years", "45 %", "£160") or a number of two or more
 * digits (years like 2023, amounts). Single digits without a unit, citation markers ({@code [2]}) and list
 * numbering are ignored. A number with a unit is verified when a passage has the same number with the
 * same kind of unit, in any supported language ("6 months" matches "6 mois"); a bare number when a passage
 * has it at all. Numbers from the question itself never count as invented.
 */
final class FigureCheck {

	/** At most this many figures are reported per answer. */
	static final int MAX_REPORTED = 5;

	private static final Map<String, String> UNITS = Map.ofEntries(Map.entry("year", "Y"), Map.entry("years", "Y"),
			Map.entry("yr", "Y"), Map.entry("yrs", "Y"), Map.entry("an", "Y"), Map.entry("ans", "Y"),
			Map.entry("année", "Y"), Map.entry("années", "Y"), Map.entry("annee", "Y"), Map.entry("annees", "Y"),
			Map.entry("month", "M"), Map.entry("months", "M"), Map.entry("mois", "M"), Map.entry("week", "W"),
			Map.entry("weeks", "W"), Map.entry("semaine", "W"), Map.entry("semaines", "W"), Map.entry("day", "D"),
			Map.entry("days", "D"), Map.entry("jour", "D"), Map.entry("jours", "D"), Map.entry("hour", "H"),
			Map.entry("hours", "H"), Map.entry("heure", "H"), Map.entry("heures", "H"), Map.entry("h", "H"),
			Map.entry("minute", "MIN"), Map.entry("minutes", "MIN"), Map.entry("min", "MIN"), Map.entry("%", "%"),
			Map.entry("percent", "%"), Map.entry("pourcent", "%"), Map.entry("people", "P"),
			Map.entry("users", "P"), Map.entry("utilisateurs", "P"), Map.entry("employees", "P"),
			Map.entry("employés", "P"), Map.entry("€", "EUR"), Map.entry("eur", "EUR"), Map.entry("euros", "EUR"),
			Map.entry("$", "USD"), Map.entry("usd", "USD"), Map.entry("£", "GBP"), Map.entry("gbp", "GBP"));

	/** An optional currency sign, a number (with separators), an optional unit word or sign. */
	private static final Pattern FIGURE = Pattern.compile(
			"(?<![\\p{L}\\d.,\\[])([€$£])?\\s?(\\d+(?:[.,  ]\\d{3})*(?:[.,]\\d+)?)(?![\\d\\]])(?:\\s?(%|[\\p{L}€$£]+))?",
			Pattern.UNICODE_CHARACTER_CLASS);

	private static final Pattern CITATION = Pattern.compile("\\[\\d+(?:\\s*,\\s*\\d+)*]");

	private static final Pattern LIST_NUMBER = Pattern.compile("(?m)^\\s*\\d+[.)]\\s");

	private FigureCheck() {
	}

	/** One figure: its digits, the kind of unit (or {@code null}) and how the answer wrote it. */
	record Figure(String digits, String unit, String text) {
	}

	/**
	 * @param answer the answer as stored (after citation clean-up)
	 * @param passages the text of the passages the answer cites (all given sources if it cites none)
	 * @param question the question, whose numbers are never reported
	 * @return figures as the answer writes them, in order, without duplicates, at most {@value #MAX_REPORTED}
	 */
	static List<String> unverified(String answer, List<String> passages, String question) {
		List<Figure> inPassages = new ArrayList<>();
		passages.forEach(p -> inPassages.addAll(figures(p, false)));
		Set<String> questionDigits = new LinkedHashSet<>();
		figures(question, false).forEach(f -> questionDigits.add(f.digits()));
		Set<String> reported = new LinkedHashSet<>();
		for (Figure figure : figures(LIST_NUMBER.matcher(CITATION.matcher(answer).replaceAll(" ")).replaceAll(" "), true)) {
			if (questionDigits.contains(figure.digits()) || verified(figure, inPassages)) {
				continue;
			}
			reported.add(figure.text());
			if (reported.size() == MAX_REPORTED) {
				break;
			}
		}
		return List.copyOf(reported);
	}

	private static boolean verified(Figure figure, List<Figure> inPassages) {
		return inPassages.stream()
			.anyMatch(p -> p.digits().equals(figure.digits())
					&& (figure.unit() == null || figure.unit().equals(p.unit())));
	}

	/**
	 * @param answerSide whether to apply the reporting threshold (passages keep every number, so that
	 * a single digit in a passage can still verify "6 months")
	 */
	static List<Figure> figures(String text, boolean answerSide) {
		List<Figure> figures = new ArrayList<>();
		Matcher matcher = FIGURE.matcher(text);
		while (matcher.find()) {
			String number = matcher.group(2);
			String digits = number.replaceAll("[^\\d]", "");
			String unit = null;
			if (matcher.group(1) != null) {
				unit = UNITS.get(matcher.group(1));
			}
			String word = matcher.group(3);
			if (unit == null && word != null) {
				unit = UNITS.get(word.toLowerCase(Locale.ROOT));
			}
			boolean hasUnit = unit != null;
			if (answerSide && !hasUnit && digits.length() < 2) {
				continue;
			}
			String written = (hasUnit && word != null && UNITS.containsKey(word.toLowerCase(Locale.ROOT)))
					? matcher.group().strip() : ((matcher.group(1) != null) ? matcher.group(1) : "") + number;
			figures.add(new Figure(digits, unit, written.strip()));
		}
		return figures;
	}

}

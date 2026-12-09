package io.aegistriage.triage.web;

final class TriageActionText {

    private TriageActionText() {
    }

    static boolean safeCharacters(String value) {

        return value.indexOf('@') < 0 && value.codePoints()
                .noneMatch(point -> Character.isISOControl(point) && point != '\n' && point != '\t');
    }
}

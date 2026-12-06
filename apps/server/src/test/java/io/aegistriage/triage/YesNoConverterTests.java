package io.aegistriage.triage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class YesNoConverterTests {

    private final YesNoConverter converter = new YesNoConverter();

    @Test
    void convertsOnlyExplicitYesAndNoValues() {

        assertThat(converter.convertToDatabaseColumn(true)).isEqualTo("Y");
        assertThat(converter.convertToDatabaseColumn(false)).isEqualTo("N");
        assertThat(converter.convertToEntityAttribute("Y")).isTrue();
        assertThat(converter.convertToEntityAttribute("N")).isFalse();
    }

    @Test
    void preservesMetadataNullAndRejectsUnknownStoredFlags() {

        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThatIllegalArgumentException().isThrownBy(() -> converter.convertToEntityAttribute(null));
        assertThatIllegalArgumentException().isThrownBy(() -> converter.convertToEntityAttribute("true"));
        assertThatIllegalArgumentException().isThrownBy(() -> converter.convertToEntityAttribute("y"));
    }
}

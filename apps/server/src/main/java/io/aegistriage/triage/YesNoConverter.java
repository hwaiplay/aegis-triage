package io.aegistriage.triage;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

@Converter
public class YesNoConverter implements AttributeConverter<Boolean, String> {

    @Override
    public String convertToDatabaseColumn(Boolean value) {

        if (value == null) {
            // Hibernate 메타데이터의 null 변환 조회 허용, 실제 컬럼은 NOT NULL
            return null;
        }
        return value ? "Y" : "N";
    }

    @Override
    public Boolean convertToEntityAttribute(String value) {

        if ("Y".equals(value)) {
            return true;
        }
        if ("N".equals(value)) {
            return false;
        }
        throw new IllegalArgumentException("허용되지 않은 여부 값입니다.");
    }
}

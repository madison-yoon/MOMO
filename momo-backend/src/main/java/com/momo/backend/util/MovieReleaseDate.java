package com.momo.backend.util;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/** 기존 두 개봉일 형식을 읽고 저장·응답은 YYYYMMDD로 통일한다. */
public final class MovieReleaseDate {
    private MovieReleaseDate() { }

    public static LocalDate parse(String value) {
        if (value == null) return null;
        String date = value.trim();
        try {
            LocalDate parsed;
            if (date.matches("\\d{8}")) {
                parsed = LocalDate.parse(date, DateTimeFormatter.BASIC_ISO_DATE);
            } else if (date.matches("\\d{4}-\\d{2}-\\d{2}")) {
                parsed = LocalDate.parse(date, DateTimeFormatter.ISO_LOCAL_DATE);
            } else {
                return null;
            }
            return parsed.getYear() > 0 ? parsed : null;
        } catch (DateTimeException invalidDate) {
            return null;
        }
    }

    public static String normalize(String value) {
        LocalDate date = parse(value);
        return date == null ? "" : date.format(DateTimeFormatter.BASIC_ISO_DATE);
    }
}

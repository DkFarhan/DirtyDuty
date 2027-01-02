package com.dirtyduty.app.config;

import java.time.LocalDate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.deser.std.StdScalarDeserializer;
import tools.jackson.databind.ext.javatime.deser.LocalDateDeserializer;
import tools.jackson.databind.module.SimpleModule;

/**
 * Dates in requests are days in people's lives: one before 1900 or after 2200 is a mistake, and is
 * answered as any other value that isn't a date (400).
 */
@Configuration
public class RequestDates {
  private static final int FIRST_YEAR = 1900;
  private static final int LAST_YEAR = 2200;

  public static boolean isReal(LocalDate date) {
    return date.getYear() >= FIRST_YEAR && date.getYear() <= LAST_YEAR;
  }

  @Bean
  JacksonModule requestDatesModule() {
    return new SimpleModule("request-dates").addDeserializer(LocalDate.class, new RealDate());
  }

  private static final class RealDate extends StdScalarDeserializer<LocalDate> {
    RealDate() {
      super(LocalDate.class);
    }

    @Override
    public LocalDate deserialize(JsonParser parser, DeserializationContext context) {
      LocalDate date = LocalDateDeserializer.INSTANCE.deserialize(parser, context);
      if (date != null && !isReal(date)) {
        context.reportInputMismatch(this, "Not a date people use");
      }
      return date;
    }
  }
}

package services.k_int.interaction.sierra;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@Serdeable
public class DateTimeRange {

	@NotNull
	LocalDateTime fromDate;

	@Nullable
	LocalDateTime to;

	// The dates are UTC. LocalDateTime.toString drops zero seconds, so the format is spelt out.
	private static final DateTimeFormatter UTC_SECONDS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'");

	@Override
	public String toString() {

		final String fromStr = UTC_SECONDS.format(fromDate);

		// Measured on two Sierra servers: a lone date matches only bibs updated on that calendar
		// day, before or after its time; "[from,]" returns every later bib
		if (to == null) {
			return "[%s,]".formatted(fromStr);
		}

		// https://sandbox.iii.com/iii/sierra-api/swagger/index.html#!/bibs/Get_a_list_of_bibs_get_1
		return String.format("[%s,%s]", fromStr, UTC_SECONDS.format(to));
	}

	public static DateTimeRange build(Consumer<DateTimeRangeBuilder> consumer) {
		DateTimeRangeBuilder builder = DateTimeRange.builder();
		consumer.accept(builder);
		return builder.build();
	}

	public static class DateTimeRangeBuilder {
		public DateTimeRangeBuilder() {
		}
		// Lombok will fill in the fields and methods
	}
}

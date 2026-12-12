package org.olf.dcb.core.deletion;

import io.micronaut.core.annotation.Nullable;
import io.r2dbc.spi.R2dbcException;

/** Why a runner stops working on a job, with the {@code seq} it last read. */
abstract sealed class DeletionStop extends RuntimeException
	permits DeletionStop.FenceLost, DeletionStop.NoBatchSlot, DeletionStop.Contended, DeletionStop.Failed {

	private final long seq;

	DeletionStop(long seq, Throwable cause) {
		super(null, cause, false, false);
		this.seq = seq;
	}

	long seq() {
		return seq;
	}

	/** Another runner holds the job or has moved it on: this one stops, and nothing is recorded. */
	static final class FenceLost extends DeletionStop {
		FenceLost(long seq) {
			super(seq, null);
		}
	}

	/** Every batch slot was taken: the job waits for the next resume. */
	static final class NoBatchSlot extends DeletionStop {
		NoBatchSlot(long seq) {
			super(seq, null);
		}
	}

	/**
	 * Another writer held a row the batch needed, until the lock timeout or a deadlock: the batch
	 * rolled back whole, and the job waits for the next resume to run it again, until
	 * {@link DeletionJobService#MAX_CONTENDED} in a row fail it as {@link Failed#CONTENDED}.
	 */
	static final class Contended extends DeletionStop {
		Contended(long seq, Throwable cause) {
			super(seq, cause);
		}
	}

	/** A batch failed: the job stops as FAILED with a code from a fixed vocabulary. */
	static final class Failed extends DeletionStop {
		static final String STATEMENT_TIMEOUT = "STATEMENT_TIMEOUT";
		static final String CONTENDED = "CONTENDED";
		static final String STILL_REFERENCED = "STILL_REFERENCED";
		static final String DATABASE = "DATABASE";
		static final String IDENTITY_PROVIDER = "IDENTITY_PROVIDER";
		static final String CHECKPOINT_VERSION = "CHECKPOINT_VERSION";
		static final String UNEXPECTED = "UNEXPECTED";

		private static final String RESTART = "The job does not restart on its own: start the same deletion again and it"
			+ " resumes from where it stopped.";

		private final String code;

		Failed(long seq, String code, Throwable cause) {
			super(seq, cause);
			this.code = code;
		}

		String code() {
			return code;
		}

		/** What a person reads about a job that failed with this code. */
		static String describe(@Nullable String code) {
			if (STILL_REFERENCED.equals(code)) {
				return "Something still refers to what the job deletes, such as records a harvest on another instance added"
					+ " while it ran. Once that has stopped: " + RESTART;
			}
			if (CONTENDED.equals(code)) {
				return "Another writer, such as a harvest or the indexer, held records the job needed each time it tried"
					+ " the same batch, " + DeletionJobService.MAX_CONTENDED + " times in a row. Once that writer has"
					+ " finished: " + RESTART;
			}

			return "The job stopped (" + code + "). " + RESTART;
		}
	}

	/** {@code failure} as a stop: a stop stands, anything else fails the job with its code. */
	static DeletionStop of(long seq, Throwable failure, String otherwise) {
		if (failure instanceof DeletionStop stop) {
			return stop;
		}
		if (failure instanceof R2dbcException database) {
			final var state = String.valueOf(database.getSqlState());
			// The indexer and ingest update clusters in batches of their own, in no fixed order
			if (state.equals("55P03") || state.equals("40P01") || state.equals("40001")) {
				return new Contended(seq, failure);
			}
			return new Failed(seq, switch (state) {
				case "57014" -> Failed.STATEMENT_TIMEOUT;
				case "23503" -> Failed.STILL_REFERENCED;
				default -> Failed.DATABASE;
			}, failure);
		}

		return new Failed(seq, otherwise, failure);
	}
}

package org.olf.dcb.request.workflow.exceptions;

import static org.olf.dcb.utils.PropertyAccessUtils.getValue;

import java.net.URI;
import java.util.Map;

import org.zalando.problem.AbstractThrowableProblem;

import lombok.EqualsAndHashCode;
import lombok.Value;

/** The chosen pickup location is at an agency that neither supplies nor borrows. */
@EqualsAndHashCode(callSuper = true)
@Value
public class PickupLocationAgencyNotParticipatingProblem extends AbstractThrowableProblem {
	String pickupLocationId;

	public PickupLocationAgencyNotParticipatingProblem(String pickupLocationId) {
		super(URI.create("https://openlibraryfoundation.atlassian.net/wiki/spaces/DCB/overview"),
			"Pickup location \"%s\" is at an agency that neither supplies nor borrows".formatted(pickupLocationId),
			null, null, null, null,
			Map.of(
				"pickupLocationId", getValue(pickupLocationId, "Unknown")
			));

		this.pickupLocationId = pickupLocationId;
	}
}

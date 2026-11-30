package com.theodomart.energy.vending.serviceImpl;

import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.error.IdempotencyConflictException;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.vending.domain.MeterCreditEntry;
import com.theodomart.energy.vending.repository.MeterCreditEntryRepository;
import com.theodomart.energy.vending.service.CreditChangeCommand;
import com.theodomart.energy.vending.service.CreditEntryView;
import com.theodomart.energy.vending.service.MeterCreditService;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The meter's balance lives on the meter (module {@code meter}); the record of every change lives here. Both are
 * written in one transaction, through {@link MeterService}, so neither can change without the other.
 */
@Service
public class MeterCreditServiceImpl implements MeterCreditService {

	private static final Logger log = LoggerFactory.getLogger(MeterCreditServiceImpl.class);

	private final MeterCreditEntryRepository entries;

	private final MeterService meters;

	private final Clock clock;

	public MeterCreditServiceImpl(MeterCreditEntryRepository entries, MeterService meters, Clock clock) {
		this.entries = entries;
		this.meters = meters;
		this.clock = clock;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public CreditEntryView apply(CreditChangeCommand command) {
		// 1. Read the balance. The meter is now in this transaction, at the version it had when read.
		Energy before = meters.creditBalance(command.meterId());
		Energy after = before.add(command.delta());

		// 2. Claim the reference before anything moves. A repeat stops here and changes nothing.
		UUID id = UUID.randomUUID();
		Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
		int inserted = entries.insertIfAbsent(id, command.meterId(), command.type().name(), command.delta().wh(),
				after.wh(), command.referenceId(), now);
		if (inserted == 0) {
			return replay(command);
		}

		// 3. Move the balance. Flushed with the version read in step 1, so a concurrent change to the meter fails
		// this transaction instead of being overwritten, and the entry above rolls back with it.
		Energy applied = meters.changeCredit(command.meterId(), command.delta());
		if (!applied.equals(after)) {
			// Cannot happen while step 1 and 3 see one version of the meter; if it ever does, stop rather than
			// commit an entry whose balance_after is wrong.
			throw new IllegalStateException("Meter " + command.meterId() + " credit moved during the change");
		}
		log.info("Meter credit changed: meterId={} type={} deltaWh={} balanceAfterWh={} referenceId={}",
				command.meterId(), command.type(), command.delta().wh(), after.wh(), command.referenceId());
		return new CreditEntryView(id, command.meterId(), command.type().name(), command.delta().wh(), after.wh(),
				command.referenceId(), now);
	}

	/** Only a repeat if it is the same change; anything else would hide a different change behind the first. */
	private CreditEntryView replay(CreditChangeCommand command) {
		MeterCreditEntry existing = entries.findByTypeAndReferenceId(command.type(), command.referenceId())
			.orElseThrow(() -> new IllegalStateException("Credit reference was taken but no entry has it"));
		if (!existing.getMeterId().equals(command.meterId()) || existing.getDeltaWh() != command.delta().wh()) {
			log.warn("Credit reference reused for a different change: referenceId={} type={}",
					command.referenceId(), command.type());
			throw new IdempotencyConflictException();
		}
		return toView(existing);
	}

	static CreditEntryView toView(MeterCreditEntry entry) {
		return new CreditEntryView(entry.getId(), entry.getMeterId(), entry.getType().name(), entry.getDeltaWh(),
				entry.getBalanceAfterWh(), entry.getReferenceId(), entry.getCreatedAt());
	}

}

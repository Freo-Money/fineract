/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.portfolio.loanaccount.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeAddedException;
import org.junit.jupiter.api.Test;

/**
 * Adding a back-dated charge to a parking loan can leave a later sweep, or a later refund, of the parked excess
 * unfunded on replay. That refusal is reported as a charge that cannot be added; any other refusal passes through
 * unchanged.
 */
class LoanChargeUnfundedSweepRefusalTest {

    @Test
    void anUnfundedSweepOnReplayBecomesAChargeThatCannotBeAdded() {
        final GeneralPlatformDomainRuleException unfunded = new GeneralPlatformDomainRuleException(
                LoanChargeWritePlatformServiceImpl.UNFUNDED_EXCESS_SWEEP_ON_REPLAY, "sweep of 3120 exceeds the parked excess pool 3020", 7L,
                BigDecimal.valueOf(3120), BigDecimal.valueOf(3020));

        final RuntimeException refusal = LoanChargeWritePlatformServiceImpl.refusalForUnfundedExcessSweep(unfunded);

        final LoanChargeCannotBeAddedException chargeRefusal = assertInstanceOf(LoanChargeCannotBeAddedException.class, refusal);
        assertEquals("error.msg.loanCharge.cannot.be.added.as.excess.sweep.would.be.unfunded", chargeRefusal.getGlobalisationMessageCode());
        assertSame(unfunded, chargeRefusal.getCause());
    }

    @Test
    void anUnfundedRefundOfParkedExcessOnReplayBecomesAChargeThatCannotBeAddedWithItsOwnRemedy() {
        final GeneralPlatformDomainRuleException unfunded = new GeneralPlatformDomainRuleException(
                LoanChargeWritePlatformServiceImpl.UNFUNDED_EXCESS_REFUND_ON_REPLAY, "refund of 3000 exceeds the parked excess of 2800", 7L,
                BigDecimal.valueOf(3000), BigDecimal.valueOf(2800));

        final RuntimeException refusal = LoanChargeWritePlatformServiceImpl.refusalForUnfundedExcessSweep(unfunded);

        final LoanChargeCannotBeAddedException chargeRefusal = assertInstanceOf(LoanChargeCannotBeAddedException.class, refusal);
        assertEquals("error.msg.loanCharge.cannot.be.added.as.excess.refund.would.be.unfunded",
                chargeRefusal.getGlobalisationMessageCode());
        // There may be no sweep to reverse, so the remedy is about the refund.
        assertTrue(chargeRefusal.getDefaultUserMessage().contains("undo the refund"), chargeRefusal.getDefaultUserMessage());
        assertSame(unfunded, chargeRefusal.getCause());
    }

    @Test
    void anyOtherRefusalIsReturnedUnchanged() {
        final GeneralPlatformDomainRuleException other = new GeneralPlatformDomainRuleException("error.msg.loan.is.charged.off",
                "charged off");

        assertSame(other, LoanChargeWritePlatformServiceImpl.refusalForUnfundedExcessSweep(other));
    }
}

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
package org.apache.fineract.portfolio.loanaccount.domain;

import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.MathUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;

/**
 * How much of a loan's parked excess can be refunded on a business date.
 * <p>
 * What is already due stays covered: the refundable amount is the parked amount minus what installments due on that
 * date still owe, so the nightly sweep can still pay them, and minus charges already due that sit on a later
 * installment (e.g. a bounce charge between two due dates), which a repayment made that day would pay before parking
 * anything. Nothing is refundable while an installment is overdue: the nightly job has yet to apply the parked money to
 * it, and a refund first would hand back money the loan is owed. Nothing is refundable either while the stored parked
 * amount differs from what the loan's transactions add up to: a refund pays out cash, so it must not rest on a figure
 * the next replay would correct.
 * <p>
 * The refund command and the refund template both use this, so the template never offers an amount the command refuses.
 *
 * @param parked
 *            the loan's parked excess
 * @param parkedInTransactions
 *            the parked excess the loan's live transactions add up to
 * @param dueNow
 *            outstanding of open installments due on the business date, and of charges due by then on later ones
 * @param oldestOverdue
 *            the earliest open installment due before the business date, or null
 * @param refundable
 *            what a refund dated on the business date may take
 */
public record ParkedExcessRefundLimit(Money parked, Money parkedInTransactions, Money dueNow,
        LoanRepaymentScheduleInstallment oldestOverdue, Money refundable) {

    public static ParkedExcessRefundLimit of(final Loan loan, final LocalDate businessDate) {
        final MonetaryCurrency currency = loan.getCurrency();
        final Money parked = Money.of(currency, loan.getTotalExcessPaymentAmount());
        final Money parkedInTransactions = Money.of(currency, loan.parkedExcessFromTransactions());
        Money dueNow = Money.zero(currency);
        LoanRepaymentScheduleInstallment oldestOverdue = null;
        for (final LoanRepaymentScheduleInstallment installment : loan.getRepaymentScheduleInstallments()) {
            if (!isOpen(installment, currency)) {
                continue;
            }
            if (DateUtils.isBefore(installment.getDueDate(), businessDate)) {
                if (oldestOverdue == null || DateUtils.isBefore(installment.getDueDate(), oldestOverdue.getDueDate())) {
                    oldestOverdue = installment;
                }
            } else if (DateUtils.isEqual(installment.getDueDate(), businessDate)) {
                dueNow = dueNow.plus(installment.getTotalOutstanding(currency));
            } else {
                dueNow = dueNow.plus(chargesAlreadyDue(loan, installment, businessDate, currency));
            }
        }
        final boolean nothingRefundable = oldestOverdue != null || !parked.isEqualTo(parkedInTransactions);
        final Money refundable = nothingRefundable ? Money.zero(currency) : MathUtil.negativeToZero(parked.minus(dueNow));
        return new ParkedExcessRefundLimit(parked, parkedInTransactions, dueNow, oldestOverdue, refundable);
    }

    /**
     * Charges due by the business date on an installment that is not due yet. The same charges a repayment on that date
     * settles before it parks anything (see settleAccruedDueChargesBeforeParking in the transaction processor).
     */
    private static Money chargesAlreadyDue(final Loan loan, final LoanRepaymentScheduleInstallment installment,
            final LocalDate businessDate, final MonetaryCurrency currency) {
        Money penalties = Money.zero(currency);
        Money fees = Money.zero(currency);
        for (final LoanCharge charge : loan.getActiveCharges()) {
            final LocalDate chargeDueDate = charge.getDueLocalDate();
            if (!charge.isChargePending() || charge.isInstalmentFee() || chargeDueDate == null
                    || DateUtils.isAfter(chargeDueDate, businessDate) || !LoanRepaymentScheduleProcessingWrapper.isInPeriod(chargeDueDate,
                            installment, loan.getRepaymentScheduleInstallments())) {
                continue;
            }
            if (charge.isPenaltyCharge()) {
                penalties = penalties.plus(charge.getAmountOutstanding(currency));
            } else {
                fees = fees.plus(charge.getAmountOutstanding(currency));
            }
        }
        // Never more than the installment itself still owes.
        return MathUtil.min(penalties, installment.getPenaltyChargesOutstanding(currency), false)
                .plus(MathUtil.min(fees, installment.getFeeChargesOutstanding(currency), false));
    }

    public boolean matchesTransactions() {
        return parked.isEqualTo(parkedInTransactions);
    }

    public boolean hasOverdueInstallment() {
        return oldestOverdue != null;
    }

    /**
     * The rule the nightly sweep of parked excess uses to pick the installments it settles. Shared so that a refund is
     * refused for exactly the installments the job would sweep.
     */
    public static boolean isOpen(final LoanRepaymentScheduleInstallment installment, final MonetaryCurrency currency) {
        return !installment.isObligationsMet() && installment.getTotalOutstanding(currency).isGreaterThanZero();
    }
}

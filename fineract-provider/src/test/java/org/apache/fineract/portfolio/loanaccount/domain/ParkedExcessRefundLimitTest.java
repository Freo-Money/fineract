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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

/**
 * How much of the parked excess can be refunded on a business date. Schedule: three installments of 3,000 principal +
 * 120 interest due 02-01, 03-01 and 04-01.
 */
class ParkedExcessRefundLimitTest {

    private static final MonetaryCurrency CURRENCY = new MonetaryCurrency("INR", 2, 1);
    private static final MockedStatic<MoneyHelper> MONEY_HELPER = Mockito.mockStatic(MoneyHelper.class);
    private static final LocalDate DUE_1 = LocalDate.of(2027, 2, 1);
    private static final LocalDate DUE_2 = LocalDate.of(2027, 3, 1);
    private static final LocalDate DUE_3 = LocalDate.of(2027, 4, 1);
    private static final BigDecimal EMI = BigDecimal.valueOf(3120);

    private Loan loan;
    private List<LoanRepaymentScheduleInstallment> installments;

    @BeforeAll
    static void init() {
        MONEY_HELPER.when(MoneyHelper::getMathContext).thenReturn(new MathContext(12, RoundingMode.HALF_EVEN));
        MONEY_HELPER.when(MoneyHelper::getRoundingMode).thenReturn(RoundingMode.HALF_EVEN);
    }

    @AfterAll
    static void destruct() {
        MONEY_HELPER.close();
    }

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Asia/Kolkata", null));
        ThreadLocalContextUtil.setActionContext(ActionContext.DEFAULT);
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, DUE_3)));
        loan = Mockito.mock(Loan.class);
        lenient().when(loan.getCurrency()).thenReturn(CURRENCY);
        installments = new ArrayList<>(List.of(installment(1, LocalDate.of(2027, 1, 1), DUE_1, BigDecimal.ZERO),
                installment(2, DUE_1, DUE_2, BigDecimal.ZERO), installment(3, DUE_2, DUE_3, BigDecimal.ZERO)));
        lenient().when(loan.getRepaymentScheduleInstallments()).thenReturn(installments);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void everythingParkedIsRefundableWhenNothingIsDueOrOverdue() {
        parked(12000);

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 1, 20));

        assertMoney(BigDecimal.valueOf(12000), limit.parked());
        assertMoney(BigDecimal.ZERO, limit.dueNow());
        assertMoney(BigDecimal.valueOf(12000), limit.refundable());
        assertFalse(limit.hasOverdueInstallment());
        assertNull(limit.oldestOverdue());
    }

    @Test
    void whatAnInstallmentDueTodayStillOwesIsKeptBack() {
        parked(12000);

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, DUE_1);

        assertMoney(EMI, limit.dueNow());
        assertMoney(BigDecimal.valueOf(8880), limit.refundable());
        assertFalse(limit.hasOverdueInstallment());
    }

    @Test
    void onlyTheOutstandingPartOfAnInstallmentDueTodayIsKeptBack() {
        parked(5000);
        installments.get(0).payInterestComponent(DUE_1, Money.of(CURRENCY, BigDecimal.valueOf(120)));
        installments.get(0).payPrincipalComponent(DUE_1, Money.of(CURRENCY, BigDecimal.valueOf(1000)));

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, DUE_1);

        assertMoney(BigDecimal.valueOf(2000), limit.dueNow());
        assertMoney(BigDecimal.valueOf(3000), limit.refundable());
    }

    @Test
    void nothingIsRefundableWhenTheInstallmentDueTodayNeedsAllOfIt() {
        parked(3120);

        assertMoney(BigDecimal.ZERO, ParkedExcessRefundLimit.of(loan, DUE_1).refundable());
    }

    @Test
    void refundableNeverGoesBelowZeroWhenLessIsParkedThanIsDueToday() {
        parked(1000);

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, DUE_1);

        assertMoney(EMI, limit.dueNow());
        assertMoney(BigDecimal.ZERO, limit.refundable());
    }

    @Test
    void anInstallmentAlreadySettledTodayKeepsNothingBack() {
        parked(7000);
        settle(installments.get(0));

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, DUE_1);

        assertMoney(BigDecimal.ZERO, limit.dueNow());
        assertMoney(BigDecimal.valueOf(7000), limit.refundable());
    }

    @Test
    void nothingIsRefundableWhileAnInstallmentIsOverdue() {
        parked(12000);

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 2, 2));

        assertTrue(limit.hasOverdueInstallment());
        assertSame(installments.get(0), limit.oldestOverdue());
        assertMoney(BigDecimal.valueOf(12000), limit.parked());
        assertMoney(BigDecimal.ZERO, limit.refundable());
    }

    @Test
    void theOldestOverdueInstallmentIsReportedWhateverTheScheduleOrder() {
        parked(12000);
        final List<LoanRepaymentScheduleInstallment> newestFirst = new ArrayList<>(installments);
        java.util.Collections.reverse(newestFirst);
        lenient().when(loan.getRepaymentScheduleInstallments()).thenReturn(newestFirst);

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, DUE_3);

        assertSame(installments.get(0), limit.oldestOverdue());
        // The installment due today is still reported, although nothing is refundable while one is overdue.
        assertMoney(EMI, limit.dueNow());
        assertMoney(BigDecimal.ZERO, limit.refundable());
    }

    @Test
    void aSettledEarlierInstallmentIsNotOverdue() {
        parked(12000);
        settle(installments.get(0));

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 2, 10));

        assertFalse(limit.hasOverdueInstallment());
        assertMoney(BigDecimal.valueOf(12000), limit.refundable());
    }

    @Test
    void anInstallmentOpenOnlyOnAFeeCounts() {
        parked(12000);
        final LoanRepaymentScheduleInstallment withFee = installment(1, LocalDate.of(2027, 1, 1), DUE_1, BigDecimal.valueOf(200));
        withFee.payInterestComponent(DUE_1, Money.of(CURRENCY, BigDecimal.valueOf(120)));
        withFee.payPrincipalComponent(DUE_1, Money.of(CURRENCY, BigDecimal.valueOf(3000)));
        installments.set(0, withFee);

        final ParkedExcessRefundLimit dueToday = ParkedExcessRefundLimit.of(loan, DUE_1);
        assertMoney(BigDecimal.valueOf(200), dueToday.dueNow());
        assertMoney(BigDecimal.valueOf(11800), dueToday.refundable());

        final ParkedExcessRefundLimit overdue = ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 2, 2));
        assertTrue(overdue.hasOverdueInstallment());
        assertEquals(0, BigDecimal.valueOf(200).compareTo(overdue.oldestOverdue().getTotalOutstanding(CURRENCY).getAmount()));
        assertMoney(BigDecimal.ZERO, overdue.refundable());
    }

    @Test
    void aChargeAlreadyDueOnAnInstallmentNotDueYetIsKeptBack() {
        // A bounce charge of 500 dated 01-15 sits on the installment due 02-01. On 01-20 a repayment would pay it
        // first.
        parked(5000);
        installments.set(0, installment(1, LocalDate.of(2027, 1, 1), DUE_1, BigDecimal.valueOf(500)));
        final LoanCharge bounce = charge(LocalDate.of(2027, 1, 15), 500, false);
        lenient().when(loan.getActiveCharges()).thenReturn(Set.of(bounce));

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 1, 20));

        assertMoney(BigDecimal.valueOf(500), limit.dueNow());
        assertMoney(BigDecimal.valueOf(4500), limit.refundable());
        assertFalse(limit.hasOverdueInstallment());
        // On the charge's own date it is due as well; the day before it is not.
        assertMoney(BigDecimal.valueOf(4500), ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 1, 15)).refundable());
        assertMoney(BigDecimal.valueOf(5000), ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 1, 14)).refundable());
    }

    @Test
    void aPenaltyAlreadyDueIsKeptBackUpToWhatTheInstallmentOwes() {
        parked(5000);
        installments.set(0, new LoanRepaymentScheduleInstallment(loan, 1, LocalDate.of(2027, 1, 1), DUE_1, BigDecimal.valueOf(3000),
                BigDecimal.valueOf(120), BigDecimal.ZERO, BigDecimal.valueOf(300), false, null, BigDecimal.ZERO));
        final LoanCharge first = charge(LocalDate.of(2027, 1, 10), 200, true);
        final LoanCharge second = charge(LocalDate.of(2027, 1, 11), 200, true);
        lenient().when(loan.getActiveCharges()).thenReturn(Set.of(first, second));

        assertMoney(BigDecimal.valueOf(300), ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 1, 20)).dueNow());
    }

    @Test
    void chargesThatNeedNoMoneyTodayKeepNothingBack() {
        parked(5000);
        installments.set(0, installment(1, LocalDate.of(2027, 1, 1), DUE_1, BigDecimal.valueOf(900)));
        final LoanCharge later = charge(LocalDate.of(2027, 1, 25), 300, false);
        final LoanCharge settled = charge(LocalDate.of(2027, 1, 10), 300, false);
        lenient().when(settled.isChargePending()).thenReturn(false);
        final LoanCharge instalmentFee = charge(LocalDate.of(2027, 1, 10), 300, false);
        lenient().when(instalmentFee.isInstalmentFee()).thenReturn(true);
        final LoanCharge undated = charge(null, 300, false);
        lenient().when(loan.getActiveCharges()).thenReturn(Set.of(later, settled, instalmentFee, undated));

        assertMoney(BigDecimal.valueOf(5000), ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 1, 20)).refundable());
    }

    @Test
    void aChargeOnTheInstallmentDueTodayIsCountedOnce() {
        parked(5000);
        installments.set(0, installment(1, LocalDate.of(2027, 1, 1), DUE_1, BigDecimal.valueOf(200)));
        final LoanCharge fee = charge(LocalDate.of(2027, 1, 15), 200, false);
        lenient().when(loan.getActiveCharges()).thenReturn(Set.of(fee));

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, DUE_1);

        assertMoney(BigDecimal.valueOf(3320), limit.dueNow());
        assertMoney(BigDecimal.valueOf(1680), limit.refundable());
    }

    @Test
    void nothingIsRefundableWhileTheStoredAmountDiffersFromTheTransactions() {
        parked(1000);
        assertTrue(ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 1, 20)).matchesTransactions());

        for (final long inTransactions : new long[] { 600, 1400 }) {
            lenient().when(loan.parkedExcessFromTransactions()).thenReturn(BigDecimal.valueOf(inTransactions));

            final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 1, 20));

            assertFalse(limit.matchesTransactions());
            assertMoney(BigDecimal.valueOf(inTransactions), limit.parkedInTransactions());
            assertMoney(BigDecimal.ZERO, limit.refundable());
        }
    }

    @Test
    void nothingParkedMeansNothingRefundable() {
        lenient().when(loan.getTotalExcessPaymentAmount()).thenReturn(null);

        final ParkedExcessRefundLimit limit = ParkedExcessRefundLimit.of(loan, LocalDate.of(2027, 1, 20));

        assertMoney(BigDecimal.ZERO, limit.parked());
        assertMoney(BigDecimal.ZERO, limit.refundable());
    }

    private void parked(final long amount) {
        lenient().when(loan.getTotalExcessPaymentAmount()).thenReturn(BigDecimal.valueOf(amount));
        lenient().when(loan.parkedExcessFromTransactions()).thenReturn(BigDecimal.valueOf(amount));
    }

    private static LoanCharge charge(final LocalDate dueDate, final long outstanding, final boolean penalty) {
        final Money amount = Money.of(CURRENCY, BigDecimal.valueOf(outstanding));
        final LoanCharge charge = Mockito.mock(LoanCharge.class);
        lenient().when(charge.getDueLocalDate()).thenReturn(dueDate);
        lenient().when(charge.isChargePending()).thenReturn(true);
        lenient().when(charge.isPenaltyCharge()).thenReturn(penalty);
        lenient().when(charge.getAmountOutstanding(CURRENCY)).thenReturn(amount);
        return charge;
    }

    private static void settle(final LoanRepaymentScheduleInstallment installment) {
        installment.payInterestComponent(installment.getDueDate(), installment.getInterestOutstanding(CURRENCY));
        installment.payPrincipalComponent(installment.getDueDate(), installment.getPrincipalOutstanding(CURRENCY));
        installment.updateObligationsMet(CURRENCY, installment.getDueDate());
    }

    private LoanRepaymentScheduleInstallment installment(final int number, final LocalDate from, final LocalDate due,
            final BigDecimal fee) {
        return new LoanRepaymentScheduleInstallment(loan, number, from, due, BigDecimal.valueOf(3000), BigDecimal.valueOf(120), fee,
                BigDecimal.ZERO, false, null, BigDecimal.ZERO);
    }

    private static void assertMoney(final BigDecimal expected, final Money actual) {
        assertEquals(0, expected.compareTo(actual.getAmount()), () -> "expected " + expected + " but was " + actual.getAmount());
    }
}

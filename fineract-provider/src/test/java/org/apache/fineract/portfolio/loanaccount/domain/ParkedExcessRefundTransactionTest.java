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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanRefundValidator;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * What the excess payment portion means on a refund: on a REFUND_FOR_ACTIVE_LOAN it is money paid out of the parked
 * excess, on a repayment it is money parked. Covers the test that tells such a refund apart, the rebuild of the parked
 * amount from the transactions, and the check that a refund was applied in full.
 */
class ParkedExcessRefundTransactionTest {

    private static final MonetaryCurrency CURRENCY = new MonetaryCurrency("INR", 2, 1);
    private static final MockedStatic<MoneyHelper> MONEY_HELPER = Mockito.mockStatic(MoneyHelper.class);
    private static final LocalDate DATE = LocalDate.of(2027, 1, 20);

    private Office office;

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
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, DATE)));
        office = mock(Office.class);
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    void onlyARefundCarryingAParkedPortionIsARefundOfParkedExcess() {
        assertTrue(refundOfParkedExcess(2000).isRefundFromParkedExcess());
        assertFalse(refund(2000).isRefundFromParkedExcess());

        // A repayment's portion is money it parked.
        final LoanTransaction repayment = repayment(LoanTransactionType.REPAYMENT, 2000);
        repayment.setExcessPayment(money(2000));
        assertFalse(repayment.isRefundFromParkedExcess());
    }

    @Test
    void aReversedRefundOfParkedExcessIsStillRecognised() {
        final LoanTransaction refund = refundOfParkedExcess(2000);
        refund.reverse();

        assertTrue(refund.isRefundFromParkedExcess());
    }

    @Test
    void theParkedAmountRebuiltFromTransactionsCountsARefundAsMoneyTakenOut() {
        final LoanTransaction repayment = repayment(LoanTransactionType.REPAYMENT, 6240);
        repayment.setExcessPayment(money(6240));
        final LoanTransaction sweep = repayment(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT, 3120);
        final LoanTransaction refund = refundOfParkedExcess(2000);
        final Loan loan = loanWith(repayment, sweep, refund);

        loan.recomputeTotalExcessPaymentAmountFromTransactions();

        // 6,240 parked - 3,120 swept - 2,000 refunded.
        assertEquals(0, BigDecimal.valueOf(1120).compareTo(loan.getTotalExcessPaymentAmount()));
    }

    @Test
    void aReversedRefundPutsItsMoneyBackInTheRebuiltParkedAmount() {
        final LoanTransaction repayment = repayment(LoanTransactionType.REPAYMENT, 6240);
        repayment.setExcessPayment(money(6240));
        final LoanTransaction sweep = repayment(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT, 3120);
        final LoanTransaction refund = refundOfParkedExcess(2000);
        refund.reverse();
        final Loan loan = loanWith(repayment, sweep, refund);

        loan.recomputeTotalExcessPaymentAmountFromTransactions();

        assertEquals(0, BigDecimal.valueOf(3120).compareTo(loan.getTotalExcessPaymentAmount()));
    }

    @Test
    void refundingEverythingParkedLeavesNothingParked() {
        final LoanTransaction repayment = repayment(LoanTransactionType.REPAYMENT, 5000);
        repayment.setExcessPayment(money(5000));
        final Loan loan = loanWith(repayment, refundOfParkedExcess(5000));

        loan.recomputeTotalExcessPaymentAmountFromTransactions();

        final BigDecimal parked = loan.getTotalExcessPaymentAmount();
        assertTrue(parked == null || parked.signum() == 0, () -> "expected nothing parked but was " + parked);
    }

    @Test
    void moreTakenOutThanWasParkedShowsAsNegativeButIsNeverStored() {
        final LoanTransaction repayment = repayment(LoanTransactionType.REPAYMENT, 600);
        repayment.setExcessPayment(money(600));
        final Loan loan = loanWith(repayment, refundOfParkedExcess(1000));

        assertEquals(0, BigDecimal.valueOf(-400).compareTo(loan.parkedExcessFromTransactions()));

        loan.recomputeTotalExcessPaymentAmountFromTransactions();
        assertEquals(0, loan.getTotalExcessPaymentAmount().signum());
    }

    @Test
    void aRefundOfParkedExcessCountsAsAppliedInFull() {
        final LoanRefundValidator validator = new LoanRefundValidator(null);
        final Loan loan = loanWith();

        assertTrue(validator.unallocatedRemainder(loan, refundOfParkedExcess(2000)).isZero());
        // A refund that placed nothing anywhere is still reported as unapplied.
        assertEquals(0, BigDecimal.valueOf(2000).compareTo(validator.unallocatedRemainder(loan, refund(2000)).getAmount()));
    }

    private Loan loanWith(final LoanTransaction... transactions) {
        final Loan loan = new Loan();
        final LoanProductRelatedDetail detail = mock(LoanProductRelatedDetail.class);
        when(detail.getCurrency()).thenReturn(CURRENCY);
        ReflectionTestUtils.setField(loan, "loanRepaymentScheduleDetail", detail);
        ReflectionTestUtils.setField(loan, "loanTransactions", new ArrayList<>(List.of(transactions)));
        return loan;
    }

    private LoanTransaction repayment(final LoanTransactionType type, final long amount) {
        return LoanTransaction.repaymentType(type, office, money(amount), null, DATE, ExternalId.empty(), null);
    }

    private LoanTransaction refund(final long amount) {
        return LoanTransaction.refundForActiveLoan(office, money(amount), null, DATE, ExternalId.empty());
    }

    private LoanTransaction refundOfParkedExcess(final long amount) {
        final LoanTransaction refund = refund(amount);
        refund.setExcessPayment(money(amount));
        return refund;
    }

    private static Money money(final long amount) {
        return Money.of(CURRENCY, BigDecimal.valueOf(amount));
    }
}

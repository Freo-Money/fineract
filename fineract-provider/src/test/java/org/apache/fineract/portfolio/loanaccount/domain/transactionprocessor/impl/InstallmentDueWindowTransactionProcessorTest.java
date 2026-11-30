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
package org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.configuration.service.TemporaryConfigurationServiceContainer;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.charge.domain.ChargeCalculationType;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.loanaccount.domain.ChangedTransactionDetail;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.AbstractLoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.MoneyHolder;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.TransactionCtx;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanChargeValidator;
import org.apache.fineract.portfolio.loanaccount.service.LoanBalanceService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Installment due window (global 'installment-due-window-days', N frozen on the repayment at posting). Every
 * installment with {@code dueDate - N <= T <= dueDate} joins the overdue/due passes in date order; repayments without a
 * frozen N (including all pre-feature ones) are processed exactly as before.
 *
 * <p>
 * Monthly schedule: older installment due 5 Nov (open: principal 3000, interest 120, fee 500, penalty 100), W due 5 Dec
 * (principal 3000, interest 120), next due 5 Jan. Payment dated 3 Dec, N = 5.
 */
public class InstallmentDueWindowTransactionProcessorTest {

    private static final int N = 5;
    private static final MonetaryCurrency CURRENCY = new MonetaryCurrency("INR", 2, 1);
    private static final MockedStatic<MoneyHelper> MONEY_HELPER = Mockito.mockStatic(MoneyHelper.class);

    private final LocalDate disbursement = LocalDate.of(2026, 10, 5);
    private final LocalDate payment = LocalDate.of(2026, 12, 3);

    private final Office office = Mockito.mock(Office.class);
    private final Loan loan = Mockito.mock(Loan.class);

    private OverdueDueInterestPrincipalOverdueDueFeesPenaltiesOrderLoanRepaymentScheduleTransactionProcessor underTest;
    private LoanRepaymentScheduleInstallment nov;
    private LoanRepaymentScheduleInstallment dec;
    private LoanRepaymentScheduleInstallment jan;

    @BeforeAll
    public static void init() throws Exception {
        MONEY_HELPER.when(MoneyHelper::getMathContext).thenReturn(new MathContext(12, RoundingMode.HALF_EVEN));
        MONEY_HELPER.when(MoneyHelper::getRoundingMode).thenReturn(RoundingMode.HALF_EVEN);
        final ConfigurationDomainService configurationDomainService = Mockito.mock(ConfigurationDomainService.class);
        Mockito.when(configurationDomainService.getTaxRoundingMode()).thenReturn(RoundingMode.HALF_EVEN);
        new TemporaryConfigurationServiceContainer(configurationDomainService).afterPropertiesSet();
    }

    @AfterAll
    public static void destruct() {
        MONEY_HELPER.close();
    }

    @BeforeEach
    public void setUp() {
        underTest = new OverdueDueInterestPrincipalOverdueDueFeesPenaltiesOrderLoanRepaymentScheduleTransactionProcessor(
                Mockito.mock(ExternalIdFactory.class), Mockito.mock(LoanChargeValidator.class), Mockito.mock(LoanBalanceService.class));
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Asia/Kolkata", null));
        ThreadLocalContextUtil.setActionContext(ActionContext.DEFAULT);
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, payment)));
        nov = installment(1, disbursement, LocalDate.of(2026, 11, 5), 500, 100);
        dec = installment(2, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 5), 0, 0);
        jan = installment(3, LocalDate.of(2026, 12, 5), LocalDate.of(2027, 1, 5), 0, 0);
    }

    @AfterEach
    public void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- processLatestTransaction (posting) ----

    @Test
    public void stampedRepayment_paysUpcomingEmiBeforeOlderFeeAndPenalty() {
        // plan row 1: older fee 500 + penalty 100 open, older EMI already paid; pays exactly the EMI 3120
        payOlderEmi();
        process(repayment(3120, N));

        assertTrue(dec.getTotalOutstanding(CURRENCY).isZero());
        assertAmount(500, nov.getFeeChargesOutstanding(CURRENCY));
        assertAmount(100, nov.getPenaltyChargesOutstanding(CURRENCY));
    }

    @Test
    public void unstampedRepayment_paysOlderFeeAndPenaltyFirst_asToday() {
        payOlderEmi();
        process(repayment(3120, null));

        assertTrue(nov.getTotalOutstanding(CURRENCY).isZero());
        assertAmount(600, dec.getTotalOutstanding(CURRENCY));
    }

    @Test
    public void stampedRepayment_olderEmiUnpaid_interestPrincipalOfBothThenCharges() {
        // plan row 2 (older penalty here 100 + fee 500): older 3120 then EMI, charges last
        process(repayment(4000, N));

        final InOrder inOrder = Mockito.inOrder(nov, dec);
        inOrder.verify(nov).payInterestComponent(eq(payment), any());
        inOrder.verify(nov).payPrincipalComponent(eq(payment), any());
        inOrder.verify(dec).payInterestComponent(eq(payment), any());
        inOrder.verify(dec).payPrincipalComponent(eq(payment), any());
        assertTrue(nov.getPrincipalOutstanding(CURRENCY).isZero());
        assertAmount(3120 - 880, dec.getTotalOutstanding(CURRENCY));
        assertAmount(600, nov.getFeeChargesOutstanding(CURRENCY).plus(nov.getPenaltyChargesOutstanding(CURRENCY)));
    }

    @Test
    public void installmentOutsideWindow_staysInAdvance() {
        payOlderEmi();
        process(repayment(3120 + 600 + 3120, N));

        // W first (I+P), then older charges; January (33 days away) is only reached afterwards, in advance
        final InOrder inOrder = Mockito.inOrder(nov, dec, jan);
        inOrder.verify(dec).payPrincipalComponent(eq(payment), any());
        inOrder.verify(nov).payFeeChargesComponent(eq(payment), any());
        inOrder.verify(jan).payInterestComponent(eq(payment), any());
        assertTrue(jan.getTotalOutstanding(CURRENCY).isZero());
    }

    @Test
    public void stampedNonRepaymentType_isNotRecognised() {
        payOlderEmi();
        final LoanTransaction goodwill = LoanTransaction.repaymentType(LoanTransactionType.GOODWILL_CREDIT, office,
                Money.of(CURRENCY, BigDecimal.valueOf(3120)), null, payment, ExternalId.empty(), null);
        goodwill.setDueWindowDays(N);
        process(goodwill);

        assertTrue(nov.getTotalOutstanding(CURRENCY).isZero());
    }

    @Test
    public void strategyOutsideScope_ignoresFrozenDays() {
        payOlderEmi();
        process(new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(Mockito.mock(ExternalIdFactory.class),
                Mockito.mock(LoanChargeValidator.class), Mockito.mock(LoanBalanceService.class)), repayment(3120, N));

        assertTrue(nov.getTotalOutstanding(CURRENCY).isZero());
        assertAmount(600, dec.getTotalOutstanding(CURRENCY));
    }

    @Test
    public void onlyTheFourOverdueDueOrderStrategiesOptIn() {
        final ExternalIdFactory ids = Mockito.mock(ExternalIdFactory.class);
        final LoanChargeValidator validator = Mockito.mock(LoanChargeValidator.class);
        final LoanBalanceService balances = Mockito.mock(LoanBalanceService.class);
        assertTrue(new OverdueDueInterestPrincipalOverdueDueFeesPenaltiesOrderLoanRepaymentScheduleTransactionProcessor(ids, validator,
                balances).isInstallmentDueWindowApplicable());
        assertTrue(new OverdueDueInterestPrincipalOverdueDuePenaltiesFeesOrderLoanRepaymentScheduleTransactionProcessor(ids, validator,
                balances).isInstallmentDueWindowApplicable());
        assertTrue(new OverdueDuePrincipalInterestOverdueDueFeesPenaltiesOrderLoanRepaymentScheduleTransactionProcessor(ids, validator,
                balances).isInstallmentDueWindowApplicable());
        assertTrue(new OverdueDuePrincipalInterestOverdueDuePenaltiesFeesOrderLoanRepaymentScheduleTransactionProcessor(ids, validator,
                balances).isInstallmentDueWindowApplicable());
        assertFalse(new OverdueDueAdvInterestPrincipalOverdueDuePenaltiesFeesOrderLoanRepaymentScheduleTransactionProcessor(ids, validator,
                balances).isInstallmentDueWindowApplicable());
        assertFalse(new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(ids, validator, balances)
                .isInstallmentDueWindowApplicable());
    }

    @Test
    public void principalFirstSibling_paysUpcomingEmiBeforeOlderCharges() {
        payOlderEmi();
        process(new OverdueDuePrincipalInterestOverdueDuePenaltiesFeesOrderLoanRepaymentScheduleTransactionProcessor(
                Mockito.mock(ExternalIdFactory.class), Mockito.mock(LoanChargeValidator.class), Mockito.mock(LoanBalanceService.class)),
                repayment(3120, N));

        assertTrue(dec.getTotalOutstanding(CURRENCY).isZero());
        assertAmount(600, nov.getTotalOutstanding(CURRENCY));
    }

    // ---- several installments in the window (weekly 24 Nov, 1 Dec, 8 Dec, 15 Dec; payment 30 Nov, N = 10) ----

    @Test
    public void severalInWindow_withOverdue_interestPrincipalInDateOrderThenCharges() {
        final LocalDate date = LocalDate.of(2026, 11, 30);
        final LoanRepaymentScheduleInstallment a = installment(1, LocalDate.of(2026, 11, 17), LocalDate.of(2026, 11, 24), 50, 0);
        final LoanRepaymentScheduleInstallment b = installment(2, LocalDate.of(2026, 11, 24), LocalDate.of(2026, 12, 1), 40, 0);
        final LoanRepaymentScheduleInstallment c = installment(3, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 8), 30, 0);
        final LoanRepaymentScheduleInstallment d = installment(4, LocalDate.of(2026, 12, 8), LocalDate.of(2026, 12, 15), 0, 0);

        process(underTest, repayment(3 * 3120 + 120, 10, date), List.of(a, b, c, d));

        final InOrder inOrder = Mockito.inOrder(a, b, c);
        inOrder.verify(a).payPrincipalComponent(eq(date), any());
        inOrder.verify(b).payPrincipalComponent(eq(date), any());
        inOrder.verify(c).payPrincipalComponent(eq(date), any());
        inOrder.verify(a).payFeeChargesComponent(eq(date), any());
        inOrder.verify(b).payFeeChargesComponent(eq(date), any());
        inOrder.verify(c).payFeeChargesComponent(eq(date), any());
        assertTrue(a.getTotalOutstanding(CURRENCY).plus(b.getTotalOutstanding(CURRENCY)).plus(c.getTotalOutstanding(CURRENCY)).isZero());
        assertAmount(3120, d.getTotalOutstanding(CURRENCY)); // 15 days away: outside the window
    }

    @Test
    public void severalInWindow_nothingOverdue_interestPrincipalOfBothBeforeCharges() {
        final LocalDate date = LocalDate.of(2026, 11, 30);
        final LoanRepaymentScheduleInstallment b = installment(1, LocalDate.of(2026, 11, 24), LocalDate.of(2026, 12, 1), 40, 0);
        final LoanRepaymentScheduleInstallment c = installment(2, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 8), 30, 0);

        process(underTest, repayment(2 * 3120 + 20, 10, date), List.of(b, c));

        assertAmount(20, b.getTotalOutstanding(CURRENCY)); // fee 40, 20 paid
        assertAmount(30, c.getTotalOutstanding(CURRENCY)); // I+P paid before any fee
    }

    @Test
    public void severalInWindow_nothingOverdue_unstampedPaysInstallmentByInstallment_asToday() {
        final LocalDate date = LocalDate.of(2026, 11, 30);
        final LoanRepaymentScheduleInstallment b = installment(1, LocalDate.of(2026, 11, 24), LocalDate.of(2026, 12, 1), 40, 0);
        final LoanRepaymentScheduleInstallment c = installment(2, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 8), 30, 0);

        process(underTest, repayment(2 * 3120 + 20, null, date), List.of(b, c));

        assertTrue(b.getTotalOutstanding(CURRENCY).isZero());
        assertAmount(50, c.getTotalOutstanding(CURRENCY)); // principal 20 + fee 30
    }

    @Test
    public void nothingOlderUnpaid_stampedAndUnstampedAllocateIdentically() {
        payOlderEmiAndCharges();
        process(repayment(3000, N));
        final Money stampedOutstanding = dec.getTotalOutstanding(CURRENCY);

        setUp();
        payOlderEmiAndCharges();
        process(repayment(3000, null));

        assertAmount(stampedOutstanding.getAmount().intValue(), dec.getTotalOutstanding(CURRENCY));
    }

    // ---- replays (reprocessLoanTransactions) ----

    @Test
    public void replay_preFeatureRepayment_staysUnstampedAndUnchanged() {
        final LoanTransaction preFeature = persisted(repayment(3120 + 3120, null), 10L);

        final ChangedTransactionDetail changes = reprocess(preFeature);

        assertNull(preFeature.getDueWindowDays());
        assertTrue(changes.getTransactionChanges().stream().allMatch(c -> c.getNewTransaction().getDueWindowDays() == null));
        // as today: older installment fully (incl. fee + penalty) before W
        assertTrue(nov.getTotalOutstanding(CURRENCY).isZero());
        assertAmount(600, dec.getTotalOutstanding(CURRENCY));
    }

    @Test
    public void replay_stampedRepayment_keepsAllocationWithoutReadingConfig() {
        final LoanTransaction stamped = persisted(repayment(3120 + 3120, N), 11L);

        reprocess(stamped);

        assertEquals(N, stamped.getDueWindowDays());
        assertTrue(dec.getTotalOutstanding(CURRENCY).isZero());
        assertAmount(600, nov.getFeeChargesOutstanding(CURRENCY).plus(nov.getPenaltyChargesOutstanding(CURRENCY)));
    }

    @Test
    public void replay_windowRetestedWithFrozenDays_whenDueDateMoves() {
        // e.g. reschedule moved W to 20 Dec: 17 days from the payment, outside the frozen N = 5
        final LoanTransaction stamped = persisted(repayment(3120 + 3120, N), 12L);
        dec = installment(2, LocalDate.of(2026, 11, 5), LocalDate.of(2026, 12, 20), 0, 0);
        jan = installment(3, LocalDate.of(2026, 12, 20), LocalDate.of(2027, 1, 20), 0, 0);

        reprocess(stamped);

        assertEquals(N, stamped.getDueWindowDays());
        assertTrue(nov.getTotalOutstanding(CURRENCY).isZero());
        assertAmount(600, dec.getTotalOutstanding(CURRENCY));
    }

    @Test
    public void replay_isIdempotent() {
        final LoanTransaction stamped = persisted(repayment(3120 + 3120, N), 13L);

        final ChangedTransactionDetail first = reprocess(stamped);
        final LoanTransaction current = first.getTransactionChanges().isEmpty() ? stamped
                : persisted(first.getTransactionChanges().get(0).getNewTransaction(), 14L);
        assertEquals(N, current.getDueWindowDays());
        final ChangedTransactionDetail second = reprocess(current);

        assertTrue(second.getTransactionChanges().isEmpty());
    }

    // ---- helpers ----

    private void payOlderEmi() {
        nov.payInterestComponent(nov.getDueDate(), Money.of(CURRENCY, BigDecimal.valueOf(120)));
        nov.payPrincipalComponent(nov.getDueDate(), Money.of(CURRENCY, BigDecimal.valueOf(3000)));
        Mockito.clearInvocations(nov);
    }

    private void payOlderEmiAndCharges() {
        payOlderEmi();
        nov.payFeeChargesComponent(nov.getDueDate(), Money.of(CURRENCY, BigDecimal.valueOf(500)));
        nov.payPenaltyChargesComponent(nov.getDueDate(), Money.of(CURRENCY, BigDecimal.valueOf(100)));
        Mockito.clearInvocations(nov);
    }

    private void process(final LoanTransaction transaction) {
        process(underTest, transaction);
    }

    private void process(final AbstractLoanRepaymentScheduleTransactionProcessor processor, final LoanTransaction transaction) {
        process(processor, transaction, List.of(nov, dec, jan));
    }

    private void process(final AbstractLoanRepaymentScheduleTransactionProcessor processor, final LoanTransaction transaction,
            final List<LoanRepaymentScheduleInstallment> installments) {
        processor.processLatestTransaction(transaction,
                new TransactionCtx(CURRENCY, new ArrayList<>(installments), new HashSet<>(), new MoneyHolder(Money.zero(CURRENCY)), null));
    }

    private ChangedTransactionDetail reprocess(final LoanTransaction transaction) {
        return underTest.reprocessLoanTransactions(disbursement, new ArrayList<>(List.of(transaction)), CURRENCY,
                new ArrayList<>(List.of(nov, dec, jan)), olderInstallmentCharges());
    }

    /**
     * Real fee 500 and penalty 100 due inside the older installment's period; replay rebuilds installment charges from
     * these.
     */
    private Set<LoanCharge> olderInstallmentCharges() {
        return new HashSet<>(Set.of(charge(1L, LocalDate.of(2026, 10, 20), 500, false), charge(2L, LocalDate.of(2026, 10, 25), 100, true)));
    }

    private static LoanCharge charge(final long id, final LocalDate dueDate, final int amount, final boolean penalty) {
        final LoanCharge charge = new LoanCharge();
        ReflectionTestUtils.setField(charge, "id", id);
        charge.setChargeTime(ChargeTimeType.SPECIFIED_DUE_DATE.getValue());
        charge.setChargeCalculation(ChargeCalculationType.FLAT.getValue());
        charge.setDueDate(dueDate);
        charge.setAmount(BigDecimal.valueOf(amount));
        charge.setAmountOutstanding(BigDecimal.valueOf(amount));
        charge.setAmountPaid(BigDecimal.ZERO);
        charge.setPenaltyCharge(penalty);
        charge.setActive(true);
        return charge;
    }

    private LoanTransaction repayment(final int amount, final Integer dueWindowDays) {
        return repayment(amount, dueWindowDays, payment);
    }

    private LoanTransaction repayment(final int amount, final Integer dueWindowDays, final LocalDate date) {
        final LoanTransaction transaction = LoanTransaction.repayment(office, Money.of(CURRENCY, BigDecimal.valueOf(amount)), null, date,
                ExternalId.empty());
        transaction.setDueWindowDays(dueWindowDays);
        return transaction;
    }

    private LoanTransaction persisted(final LoanTransaction transaction, final Long id) {
        transaction.setId(id);
        return transaction;
    }

    private LoanRepaymentScheduleInstallment installment(final int number, final LocalDate fromDate, final LocalDate dueDate, final int fee,
            final int penalty) {
        return Mockito.spy(new LoanRepaymentScheduleInstallment(loan, number, fromDate, dueDate, BigDecimal.valueOf(3000),
                BigDecimal.valueOf(120), BigDecimal.valueOf(fee), BigDecimal.valueOf(penalty), false, null, BigDecimal.ZERO));
    }

    private static void assertAmount(final int expected, final Money actual) {
        assertEquals(0, BigDecimal.valueOf(expected).compareTo(actual.getAmount()), "expected " + expected + " but was " + actual);
    }
}

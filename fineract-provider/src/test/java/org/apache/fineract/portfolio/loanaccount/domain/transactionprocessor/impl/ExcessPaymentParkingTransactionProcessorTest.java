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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.configuration.service.TemporaryConfigurationServiceContainer;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionComparator;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.AbstractLoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.MoneyHolder;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.TransactionCtx;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanChargeValidator;
import org.apache.fineract.portfolio.loanaccount.service.LoanBalanceService;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

/**
 * Excess payment parking at transaction-processor level, for every strategy parking supports
 * (LoanProductConstants.EXCESS_PAYMENT_PARKING_SUPPORTED_STRATEGIES). Schedule: disbursed 01-01, two installments of
 * 3,000 principal + 120 interest due 02-01 and 03-01. The loan returns the same schedule, so a handler that reads the
 * whole schedule (instead of the installments it is handed) pays installment 2 ahead and fails these tests.
 */
class ExcessPaymentParkingTransactionProcessorTest {

    private static final MonetaryCurrency CURRENCY = new MonetaryCurrency("INR", 2, 1);
    private static final MockedStatic<MoneyHelper> MONEY_HELPER = Mockito.mockStatic(MoneyHelper.class);
    // Paying a fee component looks up the tax rounding mode through this static holder.
    private static final MockedStatic<TemporaryConfigurationServiceContainer> CONFIGURATION = Mockito
            .mockStatic(TemporaryConfigurationServiceContainer.class);

    private static final LocalDate DISBURSED = LocalDate.of(2027, 1, 1);
    private static final LocalDate DUE_1 = LocalDate.of(2027, 2, 1);
    private static final LocalDate DUE_2 = LocalDate.of(2027, 3, 1);
    private static final BigDecimal EMI = BigDecimal.valueOf(3120);

    private final AtomicReference<BigDecimal> pool = new AtomicReference<>();
    private Loan loan;
    private Office office;

    @BeforeAll
    static void init() {
        MONEY_HELPER.when(MoneyHelper::getMathContext).thenReturn(new MathContext(12, RoundingMode.HALF_EVEN));
        MONEY_HELPER.when(MoneyHelper::getRoundingMode).thenReturn(RoundingMode.HALF_EVEN);
        CONFIGURATION.when(TemporaryConfigurationServiceContainer::getTaxRoundingMode).thenReturn(RoundingMode.HALF_EVEN);
    }

    @AfterAll
    static void destruct() {
        MONEY_HELPER.close();
        CONFIGURATION.close();
    }

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Asia/Kolkata", null));
        ThreadLocalContextUtil.setActionContext(ActionContext.DEFAULT);
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, DUE_2)));
        office = Mockito.mock(Office.class);
        loan = Mockito.mock(Loan.class);
        final LoanProductRelatedDetail detail = Mockito.mock(LoanProductRelatedDetail.class);
        lenient().when(detail.isEnableExcessPaymentParking()).thenReturn(true);
        lenient().when(loan.getLoanProductRelatedDetail()).thenReturn(detail);
        lenient().when(loan.getCurrency()).thenReturn(CURRENCY);
        lenient().when(loan.getDisbursementDate()).thenReturn(DISBURSED);
        pool.set(null);
        lenient().when(loan.getTotalExcessPaymentAmount()).thenAnswer(invocation -> pool.get());
        lenient().doAnswer(invocation -> {
            pool.set(nz(pool.get()).add(((Money) invocation.getArgument(0)).getAmount()));
            return null;
        }).when(loan).addToTotalExcessPaymentAmount(any());
        lenient().doAnswer(invocation -> {
            pool.set(nz(pool.get()).subtract(((Money) invocation.getArgument(0)).getAmount()));
            return null;
        }).when(loan).subtractFromTotalExcessPaymentAmount(any());
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    static Stream<Arguments> strategies() {
        final ExternalIdFactory externalIdFactory = Mockito.mock(ExternalIdFactory.class);
        final LoanChargeValidator chargeValidator = Mockito.mock(LoanChargeValidator.class);
        final LoanBalanceService balanceService = Mockito.mock(LoanBalanceService.class);
        return Stream.of(
                Arguments.of("MIF",
                        new FineractStyleLoanRepaymentScheduleTransactionProcessor(externalIdFactory, chargeValidator, balanceService)),
                Arguments.of("OD",
                        new OverdueDueInterestPrincipalOverdueDueFeesPenaltiesOrderLoanRepaymentScheduleTransactionProcessor(
                                externalIdFactory, chargeValidator, balanceService)),
                Arguments.of("ADV",
                        new OverdueDueAdvInterestPrincipalOverdueDuePenaltiesFeesOrderLoanRepaymentScheduleTransactionProcessor(
                                externalIdFactory, chargeValidator, balanceService)),
                Arguments.of("ADVPI",
                        new OverdueDueAdvPrincipalInterestOverdueDuePenaltiesFeesOrderLoanRepaymentScheduleTransactionProcessor(
                                externalIdFactory, chargeValidator, balanceService)),
                Arguments.of("ODIP",
                        new OverdueDueInterestPrincipalOverdueDuePenaltiesFeesOrderLoanRepaymentScheduleTransactionProcessor(
                                externalIdFactory, chargeValidator, balanceService)),
                Arguments.of("ODPI",
                        new OverdueDuePrincipalInterestOverdueDuePenaltiesFeesOrderLoanRepaymentScheduleTransactionProcessor(
                                externalIdFactory, chargeValidator, balanceService)),
                Arguments.of("IPPF",
                        new InterestPrincipalPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(externalIdFactory, chargeValidator,
                                balanceService)),
                Arguments.of("PIPF",
                        new PrincipalInterestPenaltyFeesOrderLoanRepaymentScheduleTransactionProcessor(externalIdFactory, chargeValidator,
                                balanceService)),
                Arguments.of("CREOCORE",
                        new CreocoreLoanRepaymentScheduleTransactionProcessor(externalIdFactory, chargeValidator, balanceService)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void earlyPaymentParksTheWholeAmount(final String name, final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        final LoanTransaction repayment = repayment(LocalDate.of(2027, 1, 10), BigDecimal.valueOf(6240));

        final Money overpaid = process(processor, repayment, installments);

        assertMoney(BigDecimal.ZERO, overpaid.getAmount());
        assertMoney(BigDecimal.valueOf(6240), repayment.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.valueOf(6240), pool.get());
        assertMoney(EMI, outstanding(installments.get(0)));
        assertMoney(EMI, outstanding(installments.get(1)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void paymentOnDueDateSettlesThatInstallmentAndParksTheRest(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        final LoanTransaction repayment = repayment(DUE_1, BigDecimal.valueOf(5000));

        process(processor, repayment, installments);

        assertMoney(BigDecimal.ZERO, outstanding(installments.get(0)));
        // Nothing is paid ahead into the next installment (ADV included): the rest is parked.
        assertMoney(EMI, outstanding(installments.get(1)));
        assertMoney(BigDecimal.valueOf(1880), repayment.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.valueOf(1880), pool.get());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void latePaymentSettlesTheOverdueInstallmentAndParksTheRest(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        final LoanTransaction repayment = repayment(LocalDate.of(2027, 2, 10), BigDecimal.valueOf(5000));

        process(processor, repayment, installments);

        assertMoney(BigDecimal.ZERO, outstanding(installments.get(0)));
        assertMoney(EMI, outstanding(installments.get(1)));
        assertMoney(BigDecimal.valueOf(1880), repayment.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.valueOf(1880), pool.get());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void feesAndPenaltiesOfTheDueInstallmentArePaidBeforeAnythingParks(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        // Installment 1 carries a fee of 100 and a penalty of 50: 3,270 is due on 02-01.
        final List<LoanRepaymentScheduleInstallment> installments = onLoan(new ArrayList<>(
                List.of(installment(1, DISBURSED, DUE_1, BigDecimal.valueOf(100), BigDecimal.valueOf(50)), installment(2, DUE_1, DUE_2))));
        final LoanTransaction repayment = repayment(DUE_1, BigDecimal.valueOf(3770));

        process(processor, repayment, installments);

        assertMoney(BigDecimal.ZERO, outstanding(installments.get(0)));
        assertMoney(EMI, outstanding(installments.get(1)));
        assertMoney(BigDecimal.valueOf(500), repayment.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.valueOf(500), pool.get());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void replayHonoursTheParkedMarkerAfterSettlingWhatIsDue(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        final LoanTransaction repayment = repayment(DUE_1, BigDecimal.valueOf(5000));
        repayment.setExcessPayment(Money.of(CURRENCY, BigDecimal.valueOf(1880)));

        process(processor, repayment, installments);

        assertMoney(BigDecimal.ZERO, outstanding(installments.get(0)));
        assertMoney(BigDecimal.valueOf(1880), repayment.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.valueOf(1880), pool.get());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void sweepSettlesTheDueInstallmentFromThePool(final String name, final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        pool.set(BigDecimal.valueOf(6240));
        final LoanTransaction sweep = sweep(DUE_1, EMI);

        final Money overpaid = process(processor, sweep, installments);

        assertMoney(BigDecimal.ZERO, overpaid.getAmount());
        assertMoney(BigDecimal.ZERO, outstanding(installments.get(0)));
        assertMoney(EMI, outstanding(installments.get(1)));
        assertMoney(BigDecimal.ZERO, sweep.getExcessPayment(CURRENCY).getAmount());
        assertMoney(EMI, pool.get());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void sweepReParksWhatItCannotApplyWhileAnInstallmentIsOpen(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        pool.set(BigDecimal.valueOf(5000));
        final LoanTransaction sweep = sweep(DUE_1, BigDecimal.valueOf(5000));

        final Money overpaid = process(processor, sweep, installments);

        assertMoney(BigDecimal.ZERO, overpaid.getAmount());
        assertMoney(BigDecimal.ZERO, outstanding(installments.get(0)));
        assertMoney(EMI, outstanding(installments.get(1)));
        assertMoney(BigDecimal.valueOf(1880), sweep.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.valueOf(1880), pool.get());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void sweepWithNothingOpenAfterItTurnsTheSurplusIntoOverpayment(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = onLoan(new ArrayList<>(List.of(installment(1, DISBURSED, DUE_1))));
        pool.set(BigDecimal.valueOf(3500));
        final LoanTransaction sweep = sweep(DUE_1, BigDecimal.valueOf(3500));

        final Money overpaid = process(processor, sweep, installments);

        assertMoney(BigDecimal.valueOf(380), overpaid.getAmount());
        assertMoney(BigDecimal.ZERO, outstanding(installments.get(0)));
        assertMoney(BigDecimal.ZERO, sweep.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.ZERO, pool.get());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void sweepLargerThanThePoolIsRefused(final String name, final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        pool.set(BigDecimal.valueOf(1000));
        final LoanTransaction sweep = sweep(DUE_1, EMI);

        final GeneralPlatformDomainRuleException exception = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> process(processor, sweep, installments));
        assertEquals("error.msg.loan.excess.sweep.unfunded.on.replay", exception.getGlobalisationMessageCode());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void refundOfMoneyPaidAheadAfterASameDateSweepLeavesTheSweepAlone(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        assertRefundAndSweepOnOneDate(processor, true);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void refundOfMoneyPaidAheadBeforeASameDateSweepGivesTheSameResult(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        // The order a replay uses: the refund has no same-date rank, the sweep sorts after it.
        assertRefundAndSweepOnOneDate(processor, false);
    }

    /**
     * A refund for an active loan can only return money sitting on an installment due after its date; on a parking loan
     * that is a charge paid ahead. A sweep dated the same day settles the installment due that day. Neither touches the
     * other's installment, so the result is the same whichever is processed first.
     */
    private void assertRefundAndSweepOnOneDate(final AbstractLoanRepaymentScheduleTransactionProcessor processor,
            final boolean sweepFirst) {
        final LoanRepaymentScheduleInstallment dueToday = installment(1, DISBURSED, DUE_1);
        final LoanRepaymentScheduleInstallment dueLater = installment(2, DUE_1, DUE_2, BigDecimal.valueOf(200), BigDecimal.ZERO);
        dueLater.payFeeChargesComponent(DUE_1, Money.of(CURRENCY, BigDecimal.valueOf(200)));
        final List<LoanRepaymentScheduleInstallment> installments = onLoan(new ArrayList<>(List.of(dueToday, dueLater)));
        pool.set(EMI);
        final LoanTransaction sweep = sweep(DUE_1, EMI);
        final LoanTransaction refund = transaction(LoanTransactionType.REFUND_FOR_ACTIVE_LOAN, DUE_1, BigDecimal.valueOf(200));

        for (final LoanTransaction transaction : sweepFirst ? List.of(sweep, refund) : List.of(refund, sweep)) {
            process(processor, transaction, installments);
        }

        assertMoney(BigDecimal.ZERO, outstanding(dueToday));
        assertMoney(EMI, sweep.getPrincipalPortion(CURRENCY).plus(sweep.getInterestPortion(CURRENCY)).getAmount());
        assertMoney(BigDecimal.ZERO, sweep.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.ZERO, pool.get());
        // The fee paid ahead is owed again, and nothing else on that installment was touched.
        assertMoney(BigDecimal.valueOf(3320), outstanding(dueLater));
        assertMoney(BigDecimal.valueOf(200), refund.getFeeChargesPortion(CURRENCY).getAmount());
        assertMoney(BigDecimal.ZERO, refund.getPrincipalPortion(CURRENCY).plus(refund.getInterestPortion(CURRENCY)).getAmount());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void refundOfParkedExcessDrawsFromThePoolAndTouchesNoInstallment(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        pool.set(BigDecimal.valueOf(5000));
        final LoanTransaction refund = excessRefund(LocalDate.of(2027, 1, 20), BigDecimal.valueOf(2000));

        final Money overpaid = process(processor, refund, installments);

        assertMoney(BigDecimal.ZERO, overpaid.getAmount());
        assertMoney(BigDecimal.valueOf(3000), pool.get());
        assertMoney(EMI, outstanding(installments.get(0)));
        assertMoney(EMI, outstanding(installments.get(1)));
        assertEquals(List.of(DUE_1, DUE_2), installments.stream().map(LoanRepaymentScheduleInstallment::getDueDate).toList());
        assertMoney(BigDecimal.valueOf(2000), refund.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.ZERO, refund.getPrincipalPortion(CURRENCY).getAmount());
        assertMoney(BigDecimal.ZERO, refund.getInterestPortion(CURRENCY).getAmount());
        assertMoney(BigDecimal.ZERO, refund.getOverPaymentPortion(CURRENCY).getAmount());
        assertTrue(refund.getLoanTransactionToRepaymentScheduleMappings().isEmpty());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void refundOfParkedExcessLargerThanThePoolIsRefused(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        pool.set(BigDecimal.valueOf(1000));
        final LoanTransaction refund = excessRefund(LocalDate.of(2027, 1, 20), BigDecimal.valueOf(2000));

        final GeneralPlatformDomainRuleException exception = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> process(processor, refund, installments));

        assertEquals("error.msg.loan.excess.refund.unfunded.on.replay", exception.getGlobalisationMessageCode());
        assertMoney(BigDecimal.valueOf(1000), pool.get());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void refundWithoutAParkedPortionStillUnpaysTheSchedule(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        // The refund that existed before parking: it reopens what was paid ahead and leaves the pool alone.
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        installments.get(1).payPrincipalComponent(LocalDate.of(2027, 1, 10), Money.of(CURRENCY, BigDecimal.valueOf(1000)));
        pool.set(BigDecimal.valueOf(5000));
        final LoanTransaction refund = refund(LocalDate.of(2027, 1, 20), BigDecimal.valueOf(600));

        process(processor, refund, installments);

        final LoanRepaymentScheduleInstallment second = installments.stream().filter(i -> DUE_2.equals(i.getDueDate())).findFirst()
                .orElseThrow();
        assertMoney(BigDecimal.valueOf(2720), outstanding(second));
        assertMoney(BigDecimal.valueOf(600), refund.getPrincipalPortion(CURRENCY).getAmount());
        assertMoney(BigDecimal.ZERO, refund.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.valueOf(5000), pool.get());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void replayRebuildsThePoolAroundARefundOfParkedExcess(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        final LoanTransaction repayment = repayment(LocalDate.of(2027, 1, 10), BigDecimal.valueOf(6240));
        final LoanTransaction sweep = sweep(DUE_1, EMI);
        final LoanTransaction refund = excessRefund(LocalDate.of(2027, 2, 10), BigDecimal.valueOf(3000));
        final List<LoanTransaction> transactions = new ArrayList<>(List.of(repayment, sweep, refund));
        // A stale pool: the replay starts from zero and rebuilds it.
        pool.set(BigDecimal.valueOf(777));

        // Twice: the second pass replays the portions the first one stamped and must land on the same result.
        for (int pass = 0; pass < 2; pass++) {
            processor.reprocessLoanTransactions(DISBURSED, transactions, CURRENCY, installments, new HashSet<>());

            assertMoney(BigDecimal.valueOf(120), pool.get());
            assertMoney(BigDecimal.ZERO, outstanding(installments.get(0)));
            assertMoney(EMI, outstanding(installments.get(1)));
            assertMoney(BigDecimal.valueOf(6240), repayment.getExcessPayment(CURRENCY).getAmount());
            assertMoney(BigDecimal.valueOf(3000), refund.getExcessPayment(CURRENCY).getAmount());
            assertMoney(BigDecimal.ZERO, refund.getPrincipalPortion(CURRENCY).getAmount());
            assertTrue(refund.getLoanTransactionToRepaymentScheduleMappings().isEmpty());
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("strategies")
    void replayRefusesARefundOfParkedExcessLeftWithoutFunds(final String name,
            final AbstractLoanRepaymentScheduleTransactionProcessor processor) {
        // The sweep of 02-01 takes 3,120 of the 6,240 parked, so only 3,120 is left for a refund of 3,200.
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        final LoanTransaction repayment = repayment(LocalDate.of(2027, 1, 10), BigDecimal.valueOf(6240));
        final LoanTransaction sweep = sweep(DUE_1, EMI);
        final LoanTransaction refund = excessRefund(LocalDate.of(2027, 2, 10), BigDecimal.valueOf(3200));
        final List<LoanTransaction> transactions = new ArrayList<>(List.of(repayment, sweep, refund));

        final GeneralPlatformDomainRuleException exception = assertThrows(GeneralPlatformDomainRuleException.class,
                () -> processor.reprocessLoanTransactions(DISBURSED, transactions, CURRENCY, installments, new HashSet<>()));

        assertEquals("error.msg.loan.excess.refund.unfunded.on.replay", exception.getGlobalisationMessageCode());
        assertTrue(exception.getDefaultUserMessage().contains("2027-02-10"), exception.getDefaultUserMessage());
        assertTrue(exception.getDefaultUserMessage().contains("Undo that refund first"), exception.getDefaultUserMessage());
    }

    @Test
    void bpiRepaymentCollectedAtDisbursementIsNotParked() {
        Mockito.when(loan.isBpiCollectedAtDisbursement()).thenReturn(true);
        Mockito.when(loan.getBrokenPeriodInterest()).thenReturn(BigDecimal.valueOf(200));
        final List<LoanRepaymentScheduleInstallment> installments = schedule();
        final LoanTransaction bpi = repayment(DISBURSED, BigDecimal.valueOf(200));

        process(strategy("MIF"), bpi, installments);

        assertMoney(BigDecimal.ZERO, bpi.getExcessPayment(CURRENCY).getAmount());
        assertMoney(BigDecimal.valueOf(2920), outstanding(installments.get(0)));
        assertTrue(pool.get() == null || pool.get().signum() == 0);
    }

    @Test
    void sameDateOrderIsPaymentThenSweepThenRefundAndWriteOff() {
        final LoanTransaction refund = transaction(LoanTransactionType.CREDIT_BALANCE_REFUND, DUE_1, BigDecimal.TEN);
        final LoanTransaction writeOff = transaction(LoanTransactionType.WRITEOFF, DUE_1, BigDecimal.TEN);
        final LoanTransaction sweep = sweep(DUE_1, BigDecimal.TEN);
        final LoanTransaction payment = repayment(DUE_1, BigDecimal.TEN);
        final List<LoanTransaction> transactions = new ArrayList<>(List.of(writeOff, refund, sweep, payment));

        transactions.sort(LoanTransactionComparator.INSTANCE);

        assertEquals(List.of(payment, sweep), transactions.subList(0, 2));
        assertTrue(transactions.subList(2, 4).containsAll(List.of(refund, writeOff)));
    }

    @Test
    void sameDateRecoverySortsAfterTheSweepAndKeepsItsOrderWithTheWriteOff() {
        final LoanTransaction recovery = transaction(LoanTransactionType.RECOVERY_REPAYMENT, DUE_1, BigDecimal.TEN);
        final LoanTransaction sweep = sweep(DUE_1, BigDecimal.TEN);
        final LoanTransaction writeOff = transaction(LoanTransactionType.WRITEOFF, DUE_1, BigDecimal.TEN);

        // Same rank: neither sorts ahead of the other on type alone, and both come after the sweep.
        assertEquals(0, LoanTransactionComparator.INSTANCE.compare(writeOff, recovery));
        final List<LoanTransaction> transactions = new ArrayList<>(List.of(recovery, writeOff, sweep));
        transactions.sort(LoanTransactionComparator.INSTANCE);
        assertEquals(sweep, transactions.get(0));
    }

    @Test
    void sameDateRefundOfParkedExcessSortsWithTheSweepAfterPaymentsAndBeforeACreditBalanceRefund() {
        final LoanTransaction creditBalanceRefund = transaction(LoanTransactionType.CREDIT_BALANCE_REFUND, DUE_1, BigDecimal.TEN);
        final LoanTransaction excessRefund = excessRefund(DUE_1, BigDecimal.TEN);
        final LoanTransaction sweep = sweep(DUE_1, BigDecimal.TEN);
        final LoanTransaction payment = repayment(DUE_1, BigDecimal.TEN);
        final List<LoanTransaction> transactions = new ArrayList<>(List.of(creditBalanceRefund, excessRefund, sweep, payment));

        transactions.sort(LoanTransactionComparator.INSTANCE);

        // The payment first, so one a replay re-creates (new timestamps) still funds the refund it funded before.
        assertEquals(payment, transactions.get(0));
        assertTrue(transactions.subList(1, 3).containsAll(List.of(sweep, excessRefund)));
        assertEquals(creditBalanceRefund, transactions.get(3));
        // A refund and a sweep on one date give the same result in either order: neither sorts ahead on type alone.
        assertEquals(0, LoanTransactionComparator.INSTANCE.compare(sweep, excessRefund));
    }

    @Test
    void sameDateRefundWithoutAParkedPortionKeepsItsOrderWithPayments() {
        final LoanTransaction refund = refund(DUE_1, BigDecimal.TEN);
        final LoanTransaction payment = repayment(DUE_1, BigDecimal.TEN);

        assertEquals(0, LoanTransactionComparator.INSTANCE.compare(refund, payment));
    }

    private Money process(final AbstractLoanRepaymentScheduleTransactionProcessor processor, final LoanTransaction transaction,
            final List<LoanRepaymentScheduleInstallment> installments) {
        final MoneyHolder overpaymentHolder = new MoneyHolder(Money.zero(CURRENCY));
        processor.processLatestTransaction(transaction,
                new TransactionCtx(CURRENCY, installments, new HashSet<>(), overpaymentHolder, null));
        return overpaymentHolder.getMoneyObject();
    }

    private static AbstractLoanRepaymentScheduleTransactionProcessor strategy(final String name) {
        return strategies().filter(arguments -> name.equals(arguments.get()[0])).map(arguments -> arguments.get()[1])
                .map(AbstractLoanRepaymentScheduleTransactionProcessor.class::cast).findFirst().orElseThrow();
    }

    private List<LoanRepaymentScheduleInstallment> schedule() {
        return onLoan(new ArrayList<>(List.of(installment(1, DISBURSED, DUE_1), installment(2, DUE_1, DUE_2))));
    }

    private List<LoanRepaymentScheduleInstallment> onLoan(final List<LoanRepaymentScheduleInstallment> installments) {
        lenient().when(loan.getRepaymentScheduleInstallments()).thenReturn(installments);
        return installments;
    }

    private LoanRepaymentScheduleInstallment installment(final int number, final LocalDate from, final LocalDate due) {
        return installment(number, from, due, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    private LoanRepaymentScheduleInstallment installment(final int number, final LocalDate from, final LocalDate due, final BigDecimal fee,
            final BigDecimal penalty) {
        return new LoanRepaymentScheduleInstallment(loan, number, from, due, BigDecimal.valueOf(3000), BigDecimal.valueOf(120), fee,
                penalty, false, null, BigDecimal.ZERO);
    }

    private LoanTransaction repayment(final LocalDate date, final BigDecimal amount) {
        return transaction(LoanTransactionType.REPAYMENT, date, amount);
    }

    private LoanTransaction sweep(final LocalDate date, final BigDecimal amount) {
        return transaction(LoanTransactionType.REPAYMENT_FROM_EXCESS_AMOUNT, date, amount);
    }

    /** A refund that un-pays the schedule: REFUND_FOR_ACTIVE_LOAN with no parked portion. */
    private LoanTransaction refund(final LocalDate date, final BigDecimal amount) {
        final LoanTransaction refund = LoanTransaction.refundForActiveLoan(office, Money.of(CURRENCY, amount), null, date,
                ExternalId.empty());
        refund.updateLoan(loan);
        return refund;
    }

    /** A refund paid out of the parked excess: REFUND_FOR_ACTIVE_LOAN carrying its amount as the parked portion. */
    private LoanTransaction excessRefund(final LocalDate date, final BigDecimal amount) {
        final LoanTransaction refund = refund(date, amount);
        refund.setExcessPayment(Money.of(CURRENCY, amount));
        return refund;
    }

    private LoanTransaction transaction(final LoanTransactionType type, final LocalDate date, final BigDecimal amount) {
        final LoanTransaction transaction = LoanTransaction.repaymentType(type, office, Money.of(CURRENCY, amount), null, date,
                ExternalId.empty(), null);
        transaction.updateLoan(loan);
        return transaction;
    }

    private static BigDecimal outstanding(final LoanRepaymentScheduleInstallment installment) {
        return installment.getTotalOutstanding(CURRENCY).getAmount();
    }

    private static BigDecimal nz(final BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static void assertMoney(final BigDecimal expected, final BigDecimal actual) {
        assertEquals(0, expected.compareTo(nz(actual)), () -> "expected " + expected + " but was " + actual);
    }
}

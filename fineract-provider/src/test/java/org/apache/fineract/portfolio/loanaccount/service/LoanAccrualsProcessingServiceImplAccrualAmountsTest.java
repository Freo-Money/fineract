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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.organisation.monetary.data.CurrencyData;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidBy;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidByRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleGenerator;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleGeneratorFactory;
import org.apache.fineract.portfolio.loanproduct.domain.LoanProductRelatedDetail;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * Amount level tests of the accrual engine on real schedule installments and transactions: accrual of loans closed by
 * repayment on the installment due date, accrual on foreclosure, and the signed rebuild of the installment accrued
 * amounts.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoanAccrualsProcessingServiceImplAccrualAmountsTest {

    private static final MockedStatic<MoneyHelper> MONEY_HELPER = mockStatic(MoneyHelper.class);
    private static final MonetaryCurrency CURRENCY = MonetaryCurrency.fromCurrencyData(new CurrencyData("INR", 2, 1));
    private static final LocalDate BUSINESS_DATE = LocalDate.of(2027, 12, 31);
    private static final Long LOAN_ID = 7L;

    @InjectMocks
    private LoanAccrualsProcessingServiceImpl underTest;

    @Mock
    private Loan loan;
    @Mock
    private LoanProductRelatedDetail productRelatedDetail;
    @Mock
    private LoanScheduleGenerator scheduleGenerator;
    @Mock
    private ExternalIdFactory externalIdFactory;
    @Mock
    private BusinessEventNotifierService businessEventNotifierService;
    @Mock
    private ConfigurationDomainService configurationDomainService;
    @Mock
    private LoanRepositoryWrapper loanRepositoryWrapper;
    @Mock
    private LoanTransactionRepository loanTransactionRepository;
    @Mock
    private LoanScheduleGeneratorFactory loanScheduleFactory;
    @Mock
    private LoanChargeService loanChargeService;
    @Mock
    private LoanBalanceService loanBalanceService;
    @Mock
    private LoanChargePaidByRepository loanChargePaidByRepository;
    @Mock
    private LoanJournalEntryPoster journalEntryPoster;

    private final List<LoanRepaymentScheduleInstallment> installments = new ArrayList<>();
    private final List<LoanCharge> charges = new ArrayList<>();
    private final List<LoanTransaction> postedAccruals = new ArrayList<>();

    @BeforeAll
    static void init() {
        MONEY_HELPER.when(MoneyHelper::getRoundingMode).thenReturn(RoundingMode.HALF_EVEN);
        MONEY_HELPER.when(MoneyHelper::getMathContext).thenReturn(new MathContext(12, RoundingMode.HALF_EVEN));
    }

    @AfterAll
    static void destruct() {
        MONEY_HELPER.close();
    }

    @BeforeEach
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Asia/Kolkata", null));
        ThreadLocalContextUtil.setActionContext(ActionContext.DEFAULT);
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, BUSINESS_DATE)));

        lenient().when(loan.getId()).thenReturn(LOAN_ID);
        lenient().when(loan.getCurrency()).thenReturn(CURRENCY);
        lenient().when(loan.getOffice()).thenReturn(mock(Office.class));
        lenient().when(loan.getLoanProductRelatedDetail()).thenReturn(productRelatedDetail);
        lenient().when(productRelatedDetail.getCurrency()).thenReturn(CURRENCY);
        lenient().when(loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()).thenReturn(true);
        lenient().when(loan.getRepaymentScheduleInstallments()).thenReturn(installments);
        lenient().when(loan.getRepaymentScheduleInstallments(any())).thenAnswer(invocation -> {
            final Predicate<LoanRepaymentScheduleInstallment> predicate = invocation.getArgument(0);
            return installments.stream().filter(predicate).toList();
        });
        lenient().when(loan.getRepaymentScheduleInstallment(any())).thenAnswer(invocation -> {
            final Predicate<LoanRepaymentScheduleInstallment> predicate = invocation.getArgument(0);
            return installments.stream().filter(predicate).findFirst().orElse(null);
        });
        lenient().when(loan.fetchRepaymentScheduleInstallment(any()))
                .thenAnswer(invocation -> installments.get((Integer) invocation.getArgument(0) - 1));
        lenient().when(loan.getLastLoanRepaymentScheduleInstallment()).thenAnswer(invocation -> installments.get(installments.size() - 1));
        lenient().when(loan.getLoanCharges(any())).thenAnswer(invocation -> {
            final Predicate<LoanCharge> predicate = invocation.getArgument(0);
            return charges.stream().filter(predicate).toList();
        });
        lenient().when(loan.getLoanTransactions()).thenReturn(postedAccruals);
        doAnswer(invocation -> postedAccruals.add(invocation.getArgument(0))).when(loan).addLoanTransaction(any());

        lenient().when(loanRepositoryWrapper.findOneWithNotFoundDetection(LOAN_ID)).thenReturn(loan);
        lenient().when(configurationDomainService.retrieveAccrueClosedLoansDueDateLookbackDays()).thenReturn(10L);
        lenient().when(configurationDomainService.getAccrualDateConfigForCharge()).thenReturn("due-date");
        lenient().when(configurationDomainService.getTaxRoundingMode()).thenReturn(RoundingMode.HALF_EVEN);
        lenient().when(externalIdFactory.create()).thenReturn(ExternalId.empty());
        lenient().when(loanScheduleFactory.create(any(), any())).thenReturn(scheduleGenerator);
        // on its due date an installment of an active loan has earned its whole interest
        lenient().when(scheduleGenerator.getPeriodInterestTillDate(any(), any()))
                .thenAnswer(invocation -> ((LoanRepaymentScheduleInstallment) invocation.getArgument(0)).getInterestCharged(CURRENCY));
        lenient().when(loanTransactionRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(loanTransactionRepository.saveAll(any())).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(loanTransactionRepository.findChargeAccrualAmount(any())).thenReturn(BigDecimal.ZERO);
        lenient().when(loanTransactionRepository.findChargeUnrecognizedWaivedAmount(any(), any())).thenReturn(BigDecimal.ZERO);
        lenient().when(loanTransactionRepository.findTotalUnrecognizedIncomeFromInterestWaiverByLoanAndDate(any(), any()))
                .thenReturn(BigDecimal.ZERO);
        lenient().when(loanChargeService.fetchLoanChargesById(any(), anyLong())).thenAnswer(
                invocation -> charges.stream().filter(c -> c.getId().equals(invocation.getArgument(1))).findFirst().orElse(null));
    }

    @AfterEach
    void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // --- loans closed by repayment: the remainder of an installment is accrued in full on its due date ---------------

    @Test
    void closedLoan_installmentNotYetDue_postsNothingAndKeepsTheAccruedAmount() {
        givenLoanClosedByRepayment();
        installment(1, "2027-03-15", "2027-04-15", "80.40", "80.40");
        final LoanRepaymentScheduleInstallment last = installment(2, "2027-04-15", "2027-05-15", "40.40", "24.24");

        final Map<String, Object> changes = underTest.addPeriodicAccrualsForLoanId(LOAN_ID, LocalDate.of(2027, 5, 10));

        assertThat(postedAccruals).isEmpty();
        assertThat(last.getInterestAccrued(CURRENCY).getAmount()).isEqualByComparingTo("24.24");
        assertThat(changes.get("skippedReason")).isEqualTo("no installment that is not fully accrued is due on or before the given date");
        verify(journalEntryPoster, never()).postJournalEntriesForLoanTransaction(any(), any(Boolean.class), any(Boolean.class));
    }

    @Test
    void closedLoan_onTheDueDate_postsTheRemainderDatedOnTheDueDate() {
        givenLoanClosedByRepayment();
        installment(1, "2027-03-15", "2027-04-15", "80.40", "80.40");
        final LoanRepaymentScheduleInstallment last = installment(2, "2027-04-15", "2027-05-15", "40.40", "24.24");

        final Map<String, Object> changes = underTest.addPeriodicAccrualsForLoanId(LOAN_ID, LocalDate.of(2027, 5, 15));

        assertThat(postedAccruals).hasSize(1);
        assertAccrual(postedAccruals.get(0), "2027-05-15", "16.16", "0");
        assertThat(last.getInterestAccrued(CURRENCY).getAmount()).isEqualByComparingTo("40.40");
        assertThat(changes).doesNotContainKey("skippedReason");
        assertThat(changes.get("closedLoan")).isEqualTo(Boolean.TRUE);
    }

    @Test
    void closedLoan_accruedAfterTheDueDate_isStillDatedOnTheDueDate() {
        givenLoanClosedByRepayment();
        installment(1, "2027-03-15", "2027-04-15", "80.40", "80.40");
        installment(2, "2027-04-15", "2027-05-15", "40.40", "24.24");

        underTest.addPeriodicAccrualsForLoanId(LOAN_ID, LocalDate.of(2027, 5, 18));

        assertThat(postedAccruals).hasSize(1);
        assertAccrual(postedAccruals.get(0), "2027-05-15", "16.16", "0");
    }

    @Test
    void closedLoan_twoInstallmentsPaidInAdvance_accruesEachOnItsOwnDueDate() {
        givenLoanClosedByRepayment();
        final LoanRepaymentScheduleInstallment first = installment(1, "2027-09-05", "2027-10-05", "100.00", "0");
        final LoanRepaymentScheduleInstallment second = installment(2, "2027-10-05", "2027-11-05", "90.00", "0");

        underTest.addPeriodicAccrualsForLoanId(LOAN_ID, LocalDate.of(2027, 10, 5));

        assertThat(postedAccruals).hasSize(1);
        assertAccrual(postedAccruals.get(0), "2027-10-05", "100.00", "0");
        assertThat(first.getInterestAccrued(CURRENCY).getAmount()).isEqualByComparingTo("100.00");
        assertThat(second.getInterestAccrued(CURRENCY).getAmount()).isEqualByComparingTo("0");

        underTest.addPeriodicAccrualsForLoanId(LOAN_ID, LocalDate.of(2027, 11, 5));

        assertThat(postedAccruals).hasSize(2);
        assertAccrual(postedAccruals.get(1), "2027-11-05", "90.00", "0");
        assertThat(second.getInterestAccrued(CURRENCY).getAmount()).isEqualByComparingTo("90.00");
    }

    // --- foreclosure -------------------------------------------------------------------------------------------------

    @Test
    void foreclosure_loanNeverAccrued_postsOneAccrualPerInstallmentDatedInsideItsPeriod() {
        givenActiveLoan();
        installment(1, "2027-02-15", "2027-03-15", "240.00", "0");
        installment(2, "2027-03-15", "2027-04-15", "80.40", "0");
        installment(3, "2027-04-15", "2027-05-04", "25.59", "0"); // truncated to the foreclosure date
        final LocalDate foreClosureDate = LocalDate.of(2027, 5, 4);

        underTest.processAccrualsOnLoanForeClosure(loan, foreClosureDate);

        assertThat(postedAccruals).hasSize(3);
        assertAccrual(postedAccruals.get(0), "2027-03-15", "240.00", "0");
        assertAccrual(postedAccruals.get(1), "2027-04-15", "80.40", "0");
        assertAccrual(postedAccruals.get(2), "2027-05-04", "25.59", "0");
        verify(loan, atLeastOnce()).setAccruedTill(foreClosureDate);
    }

    @Test
    void foreclosure_chargeAddedOnTheForeclosureDateAfterTheDailyAccrual_isAccruedOnTheForeclosureDate() {
        givenActiveLoan();
        installment(1, "2027-03-15", "2027-04-15", "80.40", "80.40");
        installment(2, "2027-04-15", "2027-05-04", "25.59", "25.59"); // interest already accrued by the daily run
        final LocalDate foreClosureDate = LocalDate.of(2027, 5, 4);
        final LoanCharge bounceCharge = charge(11L, foreClosureDate, foreClosureDate, "500.00");

        underTest.processAccrualsOnLoanForeClosure(loan, foreClosureDate);

        assertThat(postedAccruals).hasSize(1);
        assertAccrual(postedAccruals.get(0), "2027-05-04", "0", "500.00");
        assertThat(postedAccruals.get(0).getLoanChargesPaid()).extracting(LoanChargePaidBy::getLoanCharge).containsExactly(bounceCharge);
        assertThat(postedAccruals.get(0).getLoanChargesPaid()).extracting(LoanChargePaidBy::getAmount)
                .allSatisfy(amount -> assertThat(amount).isEqualByComparingTo("500.00"));
        assertThat(installments.get(1).getFeeAccrued(CURRENCY).getAmount()).isEqualByComparingTo("500.00");
    }

    @Test
    void foreclosure_chargeWithoutDueDate_isAccruedByItsSubmittedDate() {
        givenActiveLoan();
        installment(1, "2027-03-15", "2027-04-15", "80.40", "80.40");
        installment(2, "2027-04-15", "2027-05-04", "25.59", "25.59");
        final LocalDate foreClosureDate = LocalDate.of(2027, 5, 4);
        charge(12L, null, foreClosureDate, "300.00");

        underTest.processAccrualsOnLoanForeClosure(loan, foreClosureDate);

        assertThat(postedAccruals).hasSize(1);
        assertAccrual(postedAccruals.get(0), "2027-05-04", "0", "300.00");
    }

    @Test
    void foreclosure_backdated_foreclosureChargeSubmittedAfterTheForeclosureDate_isAccruedOnTheForeclosureDate() {
        givenActiveLoan();
        installment(1, "2027-03-15", "2027-04-15", "80.40", "80.40");
        installment(2, "2027-04-15", "2027-05-04", "25.59", "25.59");
        final LocalDate foreClosureDate = LocalDate.of(2027, 5, 4);
        final LoanCharge foreclosureCharge = charge(13L, null, LocalDate.of(2027, 5, 10), "300.00");
        lenient().when(foreclosureCharge.isDueAtForeclosure()).thenReturn(true);

        underTest.processAccrualsOnLoanForeClosure(loan, foreClosureDate);

        assertThat(postedAccruals).hasSize(1);
        assertAccrual(postedAccruals.get(0), "2027-05-04", "0", "300.00");
    }

    @Test
    void foreclosure_progressiveLoan_isNotAccruedHere() {
        givenActiveLoan();
        lenient().when(loan.isProgressiveSchedule()).thenReturn(true);
        installment(1, "2027-04-15", "2027-05-04", "25.59", "0");

        underTest.processAccrualsOnLoanForeClosure(loan, LocalDate.of(2027, 5, 4));

        assertThat(postedAccruals).isEmpty();
        verify(loan, never()).setAccruedTill(any());
    }

    // --- rebuild of the installment accrued amounts from the accrual transactions ------------------------------------

    @Test
    void reprocess_netsAdjustmentsAndIgnoresSuspenseAndWaiverWriteOffs() {
        givenActiveLoan();
        final LoanRepaymentScheduleInstallment installment = installment(1, "2027-03-15", "2027-04-15", "100.00", "0");
        final LocalDate date = LocalDate.of(2027, 4, 15);
        final List<LoanTransaction> accrualTransactions = List.of(accrualTransaction(LoanTransactionType.ACCRUAL, date, "100.00"),
                accrualTransaction(LoanTransactionType.ACCRUAL_SUSPENSE, date, "100.00"),
                accrualTransaction(LoanTransactionType.ACCRUAL_SUSPENSE_REVERSE, date, "40.00"),
                accrualTransaction(LoanTransactionType.ACCRUAL_WRITEOFF, date, "20.00"),
                accrualTransaction(LoanTransactionType.ACCRUAL_ADJUSTMENT, date, "10.00"));
        lenient().when(loanTransactionRepository.findNonReversedByLoanAndTypes(any(), any())).thenReturn(accrualTransactions);

        underTest.reprocessExistingAccruals(loan, false);

        // 100 accrued - 10 adjusted; the suspense pair only moves income between income and suspense, and the write-off
        // of a waiver is netted by the accrual calculation itself
        assertThat(installment.getInterestAccrued(CURRENCY).getAmount()).isEqualByComparingTo("90.00");
        accrualTransactions.forEach(transaction -> verify(transaction, never()).reverse());
    }

    @Test
    void reprocess_reversesTheSuspenseTwinTogetherWithItsAccrual() {
        givenActiveLoan();
        lenient().when(loan.isNpa()).thenReturn(true);
        lenient().when(loan.isInterestBearing()).thenReturn(true);
        final LoanRepaymentScheduleInstallment installment = installment(1, "2027-04-15", "2027-05-15", "40.40", "0");
        // the accrual dated on accrued_till inside a period is reversed by the rebuild and re-created by the next run
        final LocalDate accruedTill = LocalDate.of(2027, 5, 3);
        lenient().when(loan.getAccruedTill()).thenReturn(accruedTill);
        final LoanTransaction earlierAccrual = accrualTransaction(LoanTransactionType.ACCRUAL, LocalDate.of(2027, 5, 2), "22.00");
        final LoanTransaction earlierSuspense = accrualTransaction(LoanTransactionType.ACCRUAL_SUSPENSE, LocalDate.of(2027, 5, 2), "22.00");
        final LoanTransaction lastAccrual = accrualTransaction(LoanTransactionType.ACCRUAL, accruedTill, "2.24");
        final LoanTransaction lastSuspense = accrualTransaction(LoanTransactionType.ACCRUAL_SUSPENSE, accruedTill, "2.24");
        // one suspense entry covering several earlier accruals (loan turned NPA later) mirrors no single accrual
        final LoanTransaction aggregateSuspense = accrualTransaction(LoanTransactionType.ACCRUAL_SUSPENSE, accruedTill, "24.24");
        lenient().when(loanTransactionRepository.findNonReversedByLoanAndTypes(any(), any()))
                .thenReturn(List.of(earlierAccrual, earlierSuspense, lastAccrual, lastSuspense, aggregateSuspense));

        underTest.reprocessExistingAccruals(loan, true);

        verify(lastAccrual).reverse();
        verify(lastSuspense).reverse();
        verify(journalEntryPoster).postJournalEntriesForLoanTransaction(lastSuspense, false, false);
        verify(earlierAccrual, never()).reverse();
        verify(earlierSuspense, never()).reverse();
        verify(aggregateSuspense, never()).reverse();
        assertThat(installment.getInterestAccrued(CURRENCY).getAmount()).isEqualByComparingTo("22.00");
    }

    // --- accrual endpoint: why nothing was accrued
    // ---------------------------------------------------------------------

    @ParameterizedTest
    @MethodSource("notApplicableLoans")
    void endpoint_tellsWhyTheLoanIsNotAccrued(final String expectedReason, final LoanStatus status, final boolean periodicAccrual,
            final boolean chargedOff, final boolean contractTermination, final boolean npa, final boolean foreclosed) {
        lenient().when(loan.getStatus()).thenReturn(status);
        lenient().when(loan.isOpen()).thenReturn(status.isActive());
        lenient().when(loan.isClosed()).thenReturn(status.isClosed());
        lenient().when(loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()).thenReturn(periodicAccrual);
        lenient().when(loan.isChargedOff()).thenReturn(chargedOff);
        lenient().when(loan.isContractTermination()).thenReturn(contractTermination);
        lenient().when(loan.isNpa()).thenReturn(npa);
        lenient().when(loan.isForeclosure()).thenReturn(foreclosed);
        installment(1, "2027-03-15", "2027-04-15", "80.40", "0");

        final Map<String, Object> changes = underTest.addPeriodicAccrualsForLoanId(LOAN_ID, LocalDate.of(2027, 4, 15));

        assertThat(changes.get("skippedReason")).isEqualTo(expectedReason);
        assertThat(postedAccruals).isEmpty();
    }

    private static Stream<Arguments> notApplicableLoans() {
        return Stream.of(
                Arguments.of("loan product does not use periodic accrual accounting", LoanStatus.ACTIVE, false, false, false, false, false),
                Arguments.of("loan is charged off", LoanStatus.ACTIVE, true, true, false, false, false),
                Arguments.of("loan contract is terminated", LoanStatus.ACTIVE, true, false, true, false, false),
                Arguments.of("loan is closed and marked as NPA", LoanStatus.CLOSED_OBLIGATIONS_MET, true, false, false, true, false),
                Arguments.of("loan was foreclosed", LoanStatus.CLOSED_OBLIGATIONS_MET, true, false, false, false, true),
                Arguments.of("loan is not active", LoanStatus.CLOSED_WRITTEN_OFF, true, false, false, false, false));
    }

    // --- fixtures ----------------------------------------------------------------------------------------------------

    private void givenLoanClosedByRepayment() {
        lenient().when(loan.getStatus()).thenReturn(LoanStatus.CLOSED_OBLIGATIONS_MET);
        lenient().when(loan.isClosed()).thenReturn(true);
        lenient().when(loan.isOpen()).thenReturn(false);
    }

    private void givenActiveLoan() {
        lenient().when(loan.getStatus()).thenReturn(LoanStatus.ACTIVE);
        lenient().when(loan.isClosed()).thenReturn(false);
        lenient().when(loan.isOpen()).thenReturn(true);
    }

    private LoanRepaymentScheduleInstallment installment(final int number, final String fromDate, final String dueDate,
            final String interest, final String interestAccrued) {
        final LoanRepaymentScheduleInstallment installment = new LoanRepaymentScheduleInstallment(loan, number, LocalDate.parse(fromDate),
                LocalDate.parse(dueDate), new BigDecimal("1000"), new BigDecimal(interest), BigDecimal.ZERO, BigDecimal.ZERO, false, null);
        installment.setInterestAccrued(new BigDecimal(interestAccrued));
        installments.add(installment);
        return installment;
    }

    private LoanCharge charge(final Long id, final LocalDate dueDate, final LocalDate submittedOnDate, final String amount) {
        final LoanCharge loanCharge = mock(LoanCharge.class);
        final Money chargeAmount = Money.of(CURRENCY, new BigDecimal(amount));
        final Money zero = Money.zero(CURRENCY);
        lenient().when(loanCharge.getId()).thenReturn(id);
        lenient().when(loanCharge.getLoan()).thenReturn(loan);
        lenient().when(loanCharge.isActive()).thenReturn(true);
        lenient().when(loanCharge.getDueDate()).thenReturn(dueDate);
        lenient().when(loanCharge.getDueLocalDate()).thenReturn(dueDate);
        lenient().when(loanCharge.getSubmittedOnDate()).thenReturn(submittedOnDate);
        lenient().when(loanCharge.isDueInPeriod(any(), any(), any(Boolean.class))).thenAnswer(invocation -> {
            final LocalDate from = invocation.getArgument(0);
            final LocalDate to = invocation.getArgument(1);
            return dueDate != null && dueDate.isAfter(from) && !dueDate.isAfter(to);
        });
        lenient().when(loanCharge.getAmount(CURRENCY)).thenReturn(chargeAmount);
        lenient().when(loanCharge.getAmountWaived(CURRENCY)).thenReturn(zero);
        lenient().when(loanCharge.getLoanChargePaidBySet()).thenReturn(new HashSet<>());
        charges.add(loanCharge);
        return loanCharge;
    }

    private LoanTransaction accrualTransaction(final LoanTransactionType type, final LocalDate date, final String interest) {
        final LoanTransaction transaction = mock(LoanTransaction.class);
        final Money zero = Money.zero(CURRENCY);
        final Money interestPortion = Money.of(CURRENCY, new BigDecimal(interest));
        lenient().when(transaction.getTypeOf()).thenReturn(type);
        lenient().when(transaction.getTransactionDate()).thenReturn(date);
        lenient().when(transaction.getInterestPortion(CURRENCY)).thenReturn(interestPortion);
        lenient().when(transaction.getFeeChargesPortion(CURRENCY)).thenReturn(zero);
        lenient().when(transaction.getPenaltyChargesPortion(CURRENCY)).thenReturn(zero);
        lenient().when(transaction.getLoanChargesPaid()).thenReturn(new HashSet<>());
        return transaction;
    }

    private static void assertAccrual(final LoanTransaction transaction, final String date, final String interest, final String fee) {
        assertThat(transaction.getTypeOf()).isEqualTo(LoanTransactionType.ACCRUAL);
        assertThat(transaction.getTransactionDate()).isEqualTo(LocalDate.parse(date));
        assertThat(transaction.getInterestPortion(CURRENCY).getAmount()).isEqualByComparingTo(interest);
        assertThat(transaction.getFeeChargesPortion(CURRENCY).getAmount()).isEqualByComparingTo(fee);
        assertThat(transaction.getAmount(CURRENCY).getAmount()).isEqualByComparingTo(new BigDecimal(interest).add(new BigDecimal(fee)));
    }
}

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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.apache.fineract.infrastructure.businessdate.domain.BusinessDateType;
import org.apache.fineract.infrastructure.configuration.api.GlobalConfigurationConstants;
import org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainServiceJpa;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationProperty;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationRepositoryWrapper;
import org.apache.fineract.infrastructure.configuration.exception.GlobalConfigurationPropertyNotFoundException;
import org.apache.fineract.infrastructure.core.domain.ActionContext;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.domain.MoneyHelper;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.portfolio.loanaccount.data.TransactionMetaData;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.LoanRepaymentScheduleTransactionProcessor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

/**
 * Installment due window: N &gt; 0 frozen on the transaction at posting (strategy supports it, no interest
 * recalculation); an installment is in the window of a REPAYMENT dated T when dueDate - N &lt;= T &lt;= dueDate.
 */
public class InstallmentDueWindowTest {

    private static final MonetaryCurrency CURRENCY = new MonetaryCurrency("INR", 2, 1);
    private static final MockedStatic<MoneyHelper> MONEY_HELPER = Mockito.mockStatic(MoneyHelper.class);

    private final Loan loan = mock(Loan.class);
    private final LocalDate due = LocalDate.of(2026, 12, 5);
    private final LoanRepaymentScheduleInstallment nov = installment(1, LocalDate.of(2026, 10, 5), LocalDate.of(2026, 11, 5), false, false);
    private final LoanRepaymentScheduleInstallment dec = installment(2, LocalDate.of(2026, 11, 5), due, false, false);
    private final LoanRepaymentScheduleInstallment jan = installment(3, due, LocalDate.of(2027, 1, 5), false, false);

    @BeforeAll
    public static void init() {
        MONEY_HELPER.when(MoneyHelper::getMathContext).thenReturn(new MathContext(12, RoundingMode.HALF_EVEN));
        MONEY_HELPER.when(MoneyHelper::getRoundingMode).thenReturn(RoundingMode.HALF_EVEN);
    }

    @AfterAll
    public static void destruct() {
        MONEY_HELPER.close();
    }

    @BeforeEach
    public void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Asia/Kolkata", null));
        ThreadLocalContextUtil.setActionContext(ActionContext.DEFAULT);
        ThreadLocalContextUtil.setBusinessDates(new HashMap<>(Map.of(BusinessDateType.BUSINESS_DATE, due)));
    }

    @AfterEach
    public void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    // ---- window rule: dueDate - N <= T <= dueDate ----

    @Test
    public void window_boundaries() {
        assertTrue(InstallmentDueWindow.isInDueWindow(dec, repayment(due.minusDays(5), 5))); // exactly N before
        assertFalse(InstallmentDueWindow.isInDueWindow(dec, repayment(due.minusDays(6), 5))); // N + 1 before
        assertTrue(InstallmentDueWindow.isInDueWindow(dec, repayment(due.minusDays(1), 5)));
        assertTrue(InstallmentDueWindow.isInDueWindow(dec, repayment(due, 5))); // on the due date
        assertFalse(InstallmentDueWindow.isInDueWindow(nov, repayment(due.minusDays(2), 5))); // already overdue
        assertFalse(InstallmentDueWindow.isInDueWindow(jan, repayment(due.minusDays(2), 5))); // far in advance
    }

    @Test
    public void window_severalInstallmentsInside() {
        final LoanRepaymentScheduleInstallment first = installment(2, LocalDate.of(2026, 11, 24), LocalDate.of(2026, 12, 1), false, false);
        final LoanRepaymentScheduleInstallment second = installment(3, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 8), false, false);
        final LoanTransaction payment = repayment(LocalDate.of(2026, 11, 30), 10);
        assertTrue(InstallmentDueWindow.isInDueWindow(first, payment));
        assertTrue(InstallmentDueWindow.isInDueWindow(second, payment));
    }

    @Test
    public void window_noneWithoutFrozenDays_orForOtherTypes() {
        assertFalse(InstallmentDueWindow.isInDueWindow(dec, repayment(due.minusDays(1), null))); // pre-feature
        assertFalse(InstallmentDueWindow.isInDueWindow(dec, repayment(due.minusDays(1), 0))); // posted while disabled
        final LoanTransaction goodwill = LoanTransaction.repaymentType(LoanTransactionType.GOODWILL_CREDIT, mock(Office.class),
                Money.of(CURRENCY, BigDecimal.TEN), null, due.minusDays(1), ExternalId.empty(), null);
        goodwill.setDueWindowDays(5);
        assertFalse(InstallmentDueWindow.isInDueWindow(dec, goodwill));
    }

    // ---- stamp decision at posting ----

    @Test
    public void daysToStamp_configuredValue_orNothingWhenDisabled() {
        givenLoan(false);
        assertEquals(5, InstallmentDueWindow.daysToStamp(loan, supporting(true), 5));
        assertNull(InstallmentDueWindow.daysToStamp(loan, supporting(true), 0));
        assertNull(InstallmentDueWindow.daysToStamp(loan, supporting(true), -2));
    }

    @Test
    public void daysToStamp_null_whenStrategyOrLoanNotSupported() {
        givenLoan(false);
        assertNull(InstallmentDueWindow.daysToStamp(loan, supporting(false), 5)); // other strategy
        givenLoan(true);
        assertNull(InstallmentDueWindow.daysToStamp(loan, supporting(true), 5)); // interest recalculation
    }

    // ---- tripwire: copies carry the stamp ----

    @Test
    public void copies_carryTheStamp() {
        final LoanTransaction stamped = repayment(due.minusDays(2), 3);
        assertEquals(3, LoanTransaction.copyTransactionProperties(stamped).getDueWindowDays());
        assertEquals(3, stamped.copyTransactionPropertiesAndMappings(RoundingMode.HALF_EVEN).getDueWindowDays());
        assertNull(LoanTransaction.copyTransactionProperties(repayment(due.minusDays(2), null)).getDueWindowDays());

        // the whole metadata is copied, so a foreclosure keeps its sub type alongside N
        stamped.updateTransactionMetaData("{\"transactionSubType\":\"FORECLOSURE\"}");
        final LoanTransaction copy = LoanTransaction.copyTransactionProperties(stamped);
        assertEquals("FORECLOSURE", TransactionMetaData.deserialize(copy.getTransactionMetaData()).getTransactionSubType());
        assertEquals(3, copy.getDueWindowDays());
    }

    // ---- config read ----

    @Test
    public void configRead_disabledMissingNegativeGiveZero_otherErrorsPropagate() {
        final GlobalConfigurationRepositoryWrapper repository = mock(GlobalConfigurationRepositoryWrapper.class);
        final ConfigurationDomainServiceJpa service = new ConfigurationDomainServiceJpa(null, repository, null);
        final String name = GlobalConfigurationConstants.INSTALLMENT_DUE_WINDOW_DAYS;

        givenConfig(repository, name, true, 5L);
        assertEquals(5L, service.retrieveInstallmentDueWindowDays());
        givenConfig(repository, name, false, 5L);
        assertEquals(0L, service.retrieveInstallmentDueWindowDays());
        givenConfig(repository, name, true, -3L);
        assertEquals(0L, service.retrieveInstallmentDueWindowDays());

        when(repository.findOneByNameWithNotFoundDetection(name)).thenThrow(new GlobalConfigurationPropertyNotFoundException(name));
        assertEquals(0L, service.retrieveInstallmentDueWindowDays());

        Mockito.reset(repository);
        when(repository.findOneByNameWithNotFoundDetection(name)).thenThrow(new IllegalStateException("db down"));
        assertThrows(IllegalStateException.class, service::retrieveInstallmentDueWindowDays);
    }

    // ---- helpers ----

    private void givenConfig(final GlobalConfigurationRepositoryWrapper repository, final String name, final boolean enabled,
            final Long value) {
        final GlobalConfigurationProperty property = mock(GlobalConfigurationProperty.class);
        when(property.toData()).thenReturn(new GlobalConfigurationPropertyData().setName(name).setEnabled(enabled).setValue(value));
        Mockito.reset(repository);
        when(repository.findOneByNameWithNotFoundDetection(name)).thenReturn(property);
    }

    private void givenLoan(final boolean interestRecalculation) {
        Mockito.reset(loan);
        when(loan.isInterestRecalculationEnabled()).thenReturn(interestRecalculation);
    }

    private static LoanRepaymentScheduleTransactionProcessor supporting(final boolean supported) {
        final LoanRepaymentScheduleTransactionProcessor processor = mock(LoanRepaymentScheduleTransactionProcessor.class);
        when(processor.isInstallmentDueWindowApplicable()).thenReturn(supported);
        return processor;
    }

    private static LoanTransaction repayment(final LocalDate date, final Integer days) {
        final LoanTransaction transaction = LoanTransaction.repayment(mock(Office.class), Money.of(CURRENCY, BigDecimal.TEN), null, date,
                ExternalId.empty());
        transaction.setDueWindowDays(days);
        return transaction;
    }

    private LoanRepaymentScheduleInstallment installment(final int number, final LocalDate fromDate, final LocalDate dueDate,
            final boolean additional, final boolean downPayment) {
        final LoanRepaymentScheduleInstallment installment = new LoanRepaymentScheduleInstallment(loan, number, fromDate, dueDate,
                BigDecimal.valueOf(3000), BigDecimal.valueOf(120), BigDecimal.ZERO, BigDecimal.ZERO, false, null, BigDecimal.ZERO);
        installment.setAdditional(additional);
        installment.setDownPayment(downPayment);
        return installment;
    }
}

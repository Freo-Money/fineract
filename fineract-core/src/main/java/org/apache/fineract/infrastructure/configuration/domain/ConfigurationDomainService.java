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
package org.apache.fineract.infrastructure.configuration.domain;

import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.infrastructure.cache.domain.CacheType;

public interface ConfigurationDomainService {

    boolean isMakerCheckerEnabledForTask(String taskPermissionCode);

    List<String> getAllowedLoanStatusesForExternalAssetTransfer();

    List<String> getAllowedLoanStatusesOfDelayedSettlementForExternalAssetTransfer();

    boolean isSameMakerCheckerEnabled();

    boolean isAmazonS3Enabled();

    boolean isRescheduleFutureRepaymentsEnabled();

    boolean isRescheduleRepaymentsOnHolidaysEnabled();

    boolean allowTransactionsOnHolidayEnabled();

    boolean allowTransactionsOnNonWorkingDayEnabled();

    boolean isConstraintApproachEnabledForDatatables();

    boolean isEhcacheEnabled();

    void updateCache(CacheType cacheType);

    Long retrievePenaltyWaitPeriod();

    boolean isPasswordForcedResetEnable();

    Long retrievePasswordLiveTime();

    Long retrieveGraceOnPenaltyPostingPeriod();

    Long retrieveOpeningBalancesContraAccount();

    boolean isSavingsInterestPostingAtCurrentPeriodEnd();

    Integer retrieveFinancialYearBeginningMonth();

    Integer retrieveMinAllowedClientsInGroup();

    Integer retrieveMaxAllowedClientsInGroup();

    boolean isMeetingMandatoryForJLGLoans();

    int getRoundingMode();

    RoundingMode getTaxRoundingMode();

    boolean isBackdatePenaltiesEnabled();

    boolean isEnforceLoanTransactionNotBeforeLastUserTransactionEnabled();

    boolean isOrganisationstartDateEnabled();

    LocalDate retrieveOrganisationStartDate();

    boolean isPaymentTypeApplicableForDisbursementCharge();

    boolean isInterestChargedFromDateSameAsDisbursementDate();

    boolean isSkippingMeetingOnFirstDayOfMonthEnabled();

    boolean isInterestToBeRecoveredFirstWhenGreaterThanEMI();

    boolean isPrincipalCompoundingDisabledForOverdueLoans();

    Long retreivePeriodInNumberOfDaysForSkipMeetingDate();

    boolean isChangeEmiIfRepaymentDateSameAsDisbursementDateEnabled();

    boolean isDailyTPTLimitEnabled();

    Long getDailyTPTLimit();

    void removeGlobalConfigurationPropertyDataFromCache(String propertyName);

    boolean isSMSOTPDeliveryEnabled();

    boolean isEmailOTPDeliveryEnabled();

    Integer retrieveOTPCharacterLength();

    Integer retrieveOTPLiveTime();

    boolean isSubRatesEnabled();

    boolean isFirstRepaymentDateAfterRescheduleAllowedOnHoliday();

    String getAccountMappingForPaymentType();

    String getAccountMappingForCharge();

    boolean isNextDayFixedDepositInterestTransferEnabledForPeriodEnd();

    boolean retrievePivotDateConfig();

    boolean isRelaxingDaysConfigForPivotDateEnabled();

    Long retrieveRelaxingDaysConfigForPivotDate();

    boolean isBusinessDateEnabled();

    boolean isCOBDateAdjustmentEnabled();

    boolean isReversalTransactionAllowed();

    Long retrieveExternalEventsPurgeDaysCriteria();

    Long retrieveProcessedCommandsPurgeDaysCriteria();

    Long retrieveRepaymentDueDays();

    Long retrieveRepaymentOverdueDays();

    boolean isExternalIdAutoGenerationEnabled();

    boolean isAddressEnabled();

    boolean isCOBBulkEventEnabled();

    Long retrieveExternalEventBatchSize();

    String retrieveReportExportS3FolderName();

    String getAccrualDateConfigForCharge();

    String getNextPaymentDateConfigForLoan();

    boolean isImmediateChargeAccrualPostMaturityEnabled();

    boolean isSkipNpaLoansForOverduePenaltyEnabled();

    /**
     * When enabled, a refund may be accepted on a loan that closed on obligations met (status 600) and still carries
     * amounts paid in advance, reopening it to active. Disabled by default; the transaction adjustment flow is used
     * otherwise.
     */
    boolean isRefundOnClosedLoansEnabled();

    /**
     * When enabled, the expectedForeclosureAmount submitted in the loan foreclosure request must be present and must
     * match the actual computed foreclosure amount, otherwise the foreclosure is rejected. Disabled by default.
     */
    boolean isForeclosureExpectedAmountValidationEnabled();

    /**
     * Lookback in days for the "Add Periodic Accrual Transactions For Closed Loans" job: a closed / overpaid loan is
     * visited when one of its installments fell due within the last (days) days; every installment of a visited loan
     * that is due on or before the run date and not fully accrued is then accrued, dated on its due date, older ones
     * included. Null when disabled, which also switches off closed-loan accrual for the single-loan endpoint.
     */
    Long retrieveAccrueClosedLoansDueDateLookbackDays();

    String getAssetOwnerTransferOustandingInterestStrategy();

    Integer getArrearsBasedOnValue();

    /**
     * Retrieves the migration cutoff date configuration value.
     *
     * @return the migration cutoff date, or null if not configured
     */
    LocalDate retrieveMigrationCutoffDate();

    /**
     * Retrieves the last imported loan ID configuration value.
     *
     * @return the last imported loan ID, or null if not configured
     */
    Long retrieveMigrationLastImportedLoanId();

    /**
     * Number of days before an installment's due date from which the installment is treated as due (not in advance)
     * during repayment allocation.
     *
     * @return the window in days; 0 when the configuration is disabled or not set
     */
    long retrieveInstallmentDueWindowDays();
}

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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.ExternalIdFactory;
import org.apache.fineract.infrastructure.core.service.MathUtil;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanApplyOverdueChargeBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.LoanBalanceChangedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.charge.LoanAddChargeBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.charge.LoanDeleteChargeBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.charge.LoanUpdateChargeBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.charge.LoanWaiveChargeBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.charge.LoanWaiveChargeUndoBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanAccrualTransactionCreatedBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanChargeAdjustmentPostBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanChargeAdjustmentPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanChargePaymentPreBusinessEvent;
import org.apache.fineract.infrastructure.event.business.domain.loan.transaction.LoanChargeRefundBusinessEvent;
import org.apache.fineract.infrastructure.event.business.service.BusinessEventNotifierService;
import org.apache.fineract.organisation.monetary.domain.MonetaryCurrency;
import org.apache.fineract.organisation.monetary.domain.Money;
import org.apache.fineract.organisation.monetary.exception.InvalidCurrencyException;
import org.apache.fineract.portfolio.account.PortfolioAccountType;
import org.apache.fineract.portfolio.account.data.AccountTransferDTO;
import org.apache.fineract.portfolio.account.data.PortfolioAccountData;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetailRepository;
import org.apache.fineract.portfolio.account.domain.AccountTransferDetails;
import org.apache.fineract.portfolio.account.domain.AccountTransferType;
import org.apache.fineract.portfolio.account.exception.AccountTransferNotFoundException;
import org.apache.fineract.portfolio.account.service.AccountAssociationsReadPlatformService;
import org.apache.fineract.portfolio.account.service.AccountTransfersWritePlatformService;
import org.apache.fineract.portfolio.charge.domain.Charge;
import org.apache.fineract.portfolio.charge.domain.ChargeRepositoryWrapper;
import org.apache.fineract.portfolio.charge.domain.ChargeTimeType;
import org.apache.fineract.portfolio.charge.exception.ChargeCannotBeAppliedToException;
import org.apache.fineract.portfolio.charge.exception.ChargeCannotBeUpdatedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeAddedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeDeletedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBePayedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeUpdatedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeCannotBeWaivedException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeNotFoundException;
import org.apache.fineract.portfolio.charge.exception.LoanChargeWaiveCannotBeReversedException;
import org.apache.fineract.portfolio.client.domain.Client;
import org.apache.fineract.portfolio.client.exception.ClientNotActiveException;
import org.apache.fineract.portfolio.common.domain.PeriodFrequencyType;
import org.apache.fineract.portfolio.group.domain.Group;
import org.apache.fineract.portfolio.group.exception.GroupNotActiveException;
import org.apache.fineract.portfolio.loanaccount.api.LoanApiConstants;
import org.apache.fineract.portfolio.loanaccount.data.LoanChargePaidByData;
import org.apache.fineract.portfolio.loanaccount.data.ScheduleGeneratorDTO;
import org.apache.fineract.portfolio.loanaccount.domain.Loan;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountDomainService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanAccountService;
import org.apache.fineract.portfolio.loanaccount.domain.LoanCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargeEffectiveDueDateComparator;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargePaidBy;
import org.apache.fineract.portfolio.loanaccount.domain.LoanChargeRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanDisbursementDetails;
import org.apache.fineract.portfolio.loanaccount.domain.LoanEvent;
import org.apache.fineract.portfolio.loanaccount.domain.LoanInstallmentCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanLifecycleStateMachine;
import org.apache.fineract.portfolio.loanaccount.domain.LoanOverdueInstallmentCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleInstallment;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleProcessingWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepaymentScheduleTransactionProcessorFactory;
import org.apache.fineract.portfolio.loanaccount.domain.LoanRepositoryWrapper;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTrancheDisbursementCharge;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransaction;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRelation;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRelationTypeEnum;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionRepository;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.LoanRepaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.MoneyHolder;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.TransactionCtx;
import org.apache.fineract.portfolio.loanaccount.domain.transactionprocessor.impl.AdvancedPaymentScheduleTransactionProcessor;
import org.apache.fineract.portfolio.loanaccount.exception.InstallmentNotFoundException;
import org.apache.fineract.portfolio.loanaccount.exception.InvalidLoanTransactionTypeException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanChargeAdjustmentException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanChargeDeactivationException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanChargeRefundException;
import org.apache.fineract.portfolio.loanaccount.exception.LoanTransactionNotFoundException;
import org.apache.fineract.portfolio.loanaccount.loanschedule.data.OverdueLoanScheduleData;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.DefaultScheduledDateGenerator;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.LoanScheduleType;
import org.apache.fineract.portfolio.loanaccount.loanschedule.domain.ScheduledDateGenerator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanChargeApiJsonValidator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanChargeValidator;
import org.apache.fineract.portfolio.loanaccount.serialization.LoanDownPaymentTransactionValidator;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentParameter;
import org.apache.fineract.portfolio.loanaccount.service.adjustment.LoanAdjustmentService;
import org.apache.fineract.portfolio.loanaccount.service.strategy.OverdueChargeCutoffDateResolver;
import org.apache.fineract.portfolio.loanproduct.data.LoanOverdueDTO;
import org.apache.fineract.portfolio.loanproduct.exception.LinkedAccountRequiredException;
import org.apache.fineract.portfolio.note.domain.Note;
import org.apache.fineract.portfolio.note.domain.NoteRepository;
import org.apache.fineract.portfolio.paymentdetail.domain.PaymentDetail;
import org.apache.fineract.portfolio.paymentdetail.service.PaymentDetailWritePlatformService;
import org.apache.fineract.portfolio.savings.domain.SavingsAccount;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@RequiredArgsConstructor
public class LoanChargeWritePlatformServiceImpl implements LoanChargeWritePlatformService {

    private static final String AMOUNT = "amount";
    private final LoanChargeApiJsonValidator loanChargeApiJsonValidator;
    private final LoanAssembler loanAssembler;
    private final ChargeRepositoryWrapper chargeRepository;
    private final BusinessEventNotifierService businessEventNotifierService;
    private final LoanTransactionRepository loanTransactionRepository;
    private final AccountTransfersWritePlatformService accountTransfersWritePlatformService;
    private final LoanRepositoryWrapper loanRepositoryWrapper;
    private final LoanAccountDomainService loanAccountDomainService;
    private final LoanChargeRepository loanChargeRepository;
    private final LoanWritePlatformService loanWritePlatformService;
    private final LoanUtilService loanUtilService;
    private final LoanChargeReadPlatformService loanChargeReadPlatformService;
    private final LoanLifecycleStateMachine loanLifecycleStateMachine;
    private final AccountAssociationsReadPlatformService accountAssociationsReadPlatformService;
    private final FromJsonHelper fromApiJsonHelper;
    private final ConfigurationDomainService configurationDomainService;
    private final LoanRepaymentScheduleTransactionProcessorFactory loanRepaymentScheduleTransactionProcessorFactory;
    private final ExternalIdFactory externalIdFactory;
    private final AccountTransferDetailRepository accountTransferDetailRepository;
    private final LoanChargeAssembler loanChargeAssembler;
    private final PaymentDetailWritePlatformService paymentDetailWritePlatformService;
    private final NoteRepository noteRepository;
    private final LoanAccrualsProcessingService loanAccrualsProcessingService;
    private final LoanDownPaymentTransactionValidator loanDownPaymentTransactionValidator;
    private final LoanChargeValidator loanChargeValidator;
    private final LoanScheduleService loanScheduleService;
    private final ReprocessLoanTransactionsService reprocessLoanTransactionsService;
    private final LoanAccountService loanAccountService;
    private final LoanAdjustmentService loanAdjustmentService;
    private final LoanChargeService loanChargeService;
    private final LoanJournalEntryPoster loanJournalEntryPoster;
    private final OverdueChargeCutoffDateResolver overdueChargeCutoffDateResolver;
    private final LoanReadPlatformService loanReadPlatformService;

    private static boolean isPartOfThisInstallment(LoanCharge loanCharge, LoanRepaymentScheduleInstallment e) {
        return DateUtils.isAfter(loanCharge.getDueDate(), e.getFromDate()) && !DateUtils.isAfter(loanCharge.getDueDate(), e.getDueDate());
    }

    @Transactional
    @Override
    public CommandProcessingResult addLoanCharge(final Long loanId, final JsonCommand command) {
        try {
            return addLoanChargeAndReprocess(loanId, command);
        } catch (GeneralPlatformDomainRuleException e) {
            throw refusalForUnfundedExcessSweep(e);
        }
    }

    static final String UNFUNDED_EXCESS_SWEEP_ON_REPLAY = "error.msg.loan.excess.sweep.unfunded.on.replay";
    static final String UNFUNDED_EXCESS_REFUND_ON_REPLAY = "error.msg.loan.excess.refund.unfunded.on.replay";

    /**
     * On a parking loan, a back-dated charge can reopen an installment that a repayment's parked money now pays first,
     * leaving a later sweep of the parked excess (REPAYMENT_FROM_EXCESS_AMOUNT) without the money it applied; the
     * replay refuses that. Report it as a charge that cannot be added, with the remedy. Any other refusal is returned
     * unchanged.
     */
    static RuntimeException refusalForUnfundedExcessSweep(final GeneralPlatformDomainRuleException e) {
        if (UNFUNDED_EXCESS_REFUND_ON_REPLAY.equals(e.getGlobalisationMessageCode())) {
            // The same cause, met by a refund paid out of the parked excess instead of a sweep. There may be no sweep
            // to reverse, so the remedy differs.
            return new LoanChargeCannotBeAddedException("loanCharge", "excess.refund.would.be.unfunded",
                    "This charge cannot be added: with it, a refund of parked excess would pay out more than was parked on its date,"
                            + " because money parked earlier would pay the charge's installment first. Date the charge after that"
                            + " refund, or undo the refund and then add the charge.",
                    e);
        }
        if (!UNFUNDED_EXCESS_SWEEP_ON_REPLAY.equals(e.getGlobalisationMessageCode())) {
            return e;
        }
        final String defaultUserMessage = "This charge cannot be added: with it, a 'Repayment From Excess Amount' would apply more than"
                + " is parked, because money parked earlier would pay the charge's installment first. Reverse the 'Repayment From"
                + " Excess Amount' transactions dated after the charge's date, latest first, then add the charge. The installments"
                + " they paid are then settled again from what is parked or paid later, so some may show as paid late.";
        return new LoanChargeCannotBeAddedException("loanCharge", "excess.sweep.would.be.unfunded", defaultUserMessage, e);
    }

    private CommandProcessingResult addLoanChargeAndReprocess(final Long loanId, final JsonCommand command) {
        this.loanChargeApiJsonValidator.validateAddLoanCharge(command.json());

        Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        if (loan.isChargedOff()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.is.charged.off",
                    "Adding charge to Loan: " + loanId + " is not allowed. Loan Account is Charged-off", loanId);
        }
        List<LoanDisbursementDetails> loanDisburseDetails = loan.getDisbursementDetails();
        final Long chargeDefinitionId = command.longValueOfParameterNamed("chargeId");
        final Charge chargeDefinition = this.chargeRepository.findOneWithNotFoundDetection(chargeDefinitionId);
        if (loan.isNpa() && chargeDefinition.isPenalty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.penalty.not.allowed.when.npa",
                    "Adding penalty charge to Loan: " + loanId + " is not allowed while the loan is classified as NPA", loanId);
        }

        if (loan.isDisbursed() && chargeDefinition.isDisbursementCharge()) {
            // validates whether any pending disbursements are available to
            // apply this charge
            validateAddingNewChargeAllowed(loanDisburseDetails);
        }

        boolean isAppliedOnBackDate = false;
        LoanCharge loanCharge = null;
        LocalDate recalculateFrom = loan.fetchInterestRecalculateFromDate();
        LocalDate transactionDate = null;
        if (chargeDefinition.isPercentageOfDisbursementAmount()) {
            LoanTrancheDisbursementCharge loanTrancheDisbursementCharge;
            ExternalId externalId = externalIdFactory.createFromCommand(command, "externalId");
            boolean isFirst = true;
            for (LoanDisbursementDetails disbursementDetail : loanDisburseDetails) {
                if (disbursementDetail.actualDisbursementDate() == null) {
                    // If multiple charges to be applied, only the first one will get the provided externalId, for the
                    // rest we generate new ones (if needed)
                    if (!isFirst) {
                        externalId = externalIdFactory.create();
                    }
                    LocalDate dueDate = disbursementDetail.expectedDisbursementDateAsLocalDate();
                    loanCharge = loanChargeAssembler.createNewWithoutLoan(chargeDefinition, disbursementDetail.principal(), null, null,
                            null, dueDate, null, null, externalId);
                    loanTrancheDisbursementCharge = new LoanTrancheDisbursementCharge(loanCharge, disbursementDetail);
                    loanCharge.updateLoanTrancheDisbursementCharge(loanTrancheDisbursementCharge);
                    businessEventNotifierService.notifyPreBusinessEvent(new LoanAddChargeBusinessEvent(loanCharge));
                    validateAddLoanCharge(loan, chargeDefinition, loanCharge);
                    addCharge(loan, chargeDefinition, loanCharge);
                    isAppliedOnBackDate = true;
                    if (DateUtils.isAfter(recalculateFrom, dueDate)) {
                        recalculateFrom = dueDate;
                    }
                    if (isFirst) {
                        transactionDate = loanCharge.getEffectiveDueDate();
                    }
                    isFirst = false;
                }
            }
            if (loanCharge == null) {
                final String errorMessage = "Charge with identifier " + chargeDefinition.getId()
                        + " cannot be applied: No valid loan disbursement available";
                throw new ChargeCannotBeAppliedToException("loan", errorMessage, chargeDefinition.getId());
            }
            loan.addTrancheLoanCharge(chargeDefinition);
        } else {
            loanCharge = loanChargeAssembler.createNewFromJson(loan, chargeDefinition, command);
            businessEventNotifierService.notifyPreBusinessEvent(new LoanAddChargeBusinessEvent(loanCharge));

            validateAddLoanCharge(loan, chargeDefinition, loanCharge);
            isAppliedOnBackDate = addCharge(loan, chargeDefinition, loanCharge);
            if (DateUtils.isAfter(recalculateFrom, loanCharge.getDueLocalDate())) {
                isAppliedOnBackDate = true;
                recalculateFrom = loanCharge.getDueLocalDate();
            }
            transactionDate = loanCharge.getEffectiveDueDate();
        }

        boolean reprocessRequired = true;
        // overpaid transactions will be reprocessed and pay this charge
        boolean overpaidReprocess = !loanCharge.isDueAtDisbursement() && !loanCharge.isPaid() && loan.getStatus().isOverpaid();
        if (!overpaidReprocess && loan.isInterestBearingAndInterestRecalculationEnabled()) {
            if (isAppliedOnBackDate && loan.isFeeCompoundingEnabledForInterestRecalculation()) {
                loan = runScheduleRecalculation(loan, recalculateFrom);
                reprocessRequired = false;
            }
            this.loanWritePlatformService.updateOriginalSchedule(loan);
        }
        if (!overpaidReprocess && AdvancedPaymentScheduleTransactionProcessor.ADVANCED_PAYMENT_ALLOCATION_STRATEGY
                .equals(loan.transactionProcessingStrategy())) {
            // [For Adv payment allocation strategy] check if charge due date is earlier than last transaction
            // date, if yes trigger reprocess else no reprocessing
            final Optional<LocalDate> lastPaymentTransactionDate = loanTransactionRepository.findLastTransactionDateForReprocessing(loan);
            if (lastPaymentTransactionDate.isPresent()
                    && DateUtils.isAfter(loanCharge.getEffectiveDueDate(), lastPaymentTransactionDate.get())) {
                reprocessRequired = false;
            }
        }

        if (reprocessRequired) {
            if (loan.isProgressiveSchedule() && ((loan.hasChargeOffTransaction() && loan.hasAccelerateChargeOffStrategy())
                    || loan.hasContractTerminationTransaction())) {
                final ScheduleGeneratorDTO scheduleGeneratorDTO = loanUtilService.buildScheduleGeneratorDTO(loan, null);
                loanScheduleService.regenerateRepaymentSchedule(loan, scheduleGeneratorDTO);
            }

            if (overpaidReprocess) {
                reprocessLoanTransactionsService.reprocessTransactionsWithPostTransactionChecks(loan, transactionDate);
            } else {
                reprocessLoanTransactionsService.reprocessTransactions(loan);
            }
            loanLifecycleStateMachine.determineAndTransition(loan, transactionDate);
            loan = loanAccountService.saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
        }

        if (loan.isInterestBearingAndInterestRecalculationEnabled() && isAppliedOnBackDate
                && loan.isFeeCompoundingEnabledForInterestRecalculation()) {
            loanAccrualsProcessingService.processAccrualsOnInterestRecalculation(loan, true, true);
        }
        // Parking loan holding a pool: a charge that lands on an installment already due (e.g. a bounce charge on a due
        // date the pool already paid, or a post-maturity fee on an overpaid loan) is settled from the pool on that due
        // date, as the nightly job would have done. A charge on an installment not yet due waits for its due date.
        this.loanAccountDomainService.settleParkedExcessForDueDatesFrom(loan, transactionDate, false);
        this.loanAccountDomainService.setLoanDelinquencyTag(loan, DateUtils.getBusinessLocalDate());

        businessEventNotifierService.notifyPostBusinessEvent(new LoanAddChargeBusinessEvent(loanCharge));
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));

        return new CommandProcessingResultBuilder().withCommandId(command.commandId()) //
                .withEntityId(loanCharge.getId()) //
                .withEntityExternalId(loanCharge.getExternalId()) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult loanChargeRefund(final Long loanId, final JsonCommand command) {

        this.loanChargeApiJsonValidator.validateLoanChargeRefundTransaction(command.json());

        final Long loanChargeId = command.longValueOfParameterNamed("loanChargeId");
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);

        final Integer installmentNumber = command.integerValueOfParameterNamed("installmentNumber");
        final LocalDate dueDate = command.localDateValueOfParameterNamed("dueDate");
        final BigDecimal transactionAmount = command.bigDecimalValueOfParameterNamed("transactionAmount");

        final LoanInstallmentCharge installmentChargeEntry = loanChargeRefundEntranceValidation(loanCharge, installmentNumber, dueDate);
        Integer installmentNumberIdentified = null;
        if (installmentChargeEntry != null) {
            installmentNumberIdentified = installmentChargeEntry.getRepaymentInstallment().getInstallmentNumber();
        }
        final BigDecimal fullRefundAbleAmount = loanChargeValidateRefundAmount(loanCharge, installmentChargeEntry, transactionAmount);

        JsonCommand repaymentJsonCommand = adaptLoanChargeRefundCommandForFurtherRepaymentProcessing(command, fullRefundAbleAmount);

        boolean isRecoveryRepayment = false;
        String chargeRefundChargeType = "F";
        if (loanCharge.isPenaltyCharge()) {
            chargeRefundChargeType = "P";
        }
        // chargeRefundChargeType only included as a parameter for accounting reason - in order to identify whether fee
        // or penalty GL account is relevant
        CommandProcessingResult result = loanWritePlatformService.makeLoanRepaymentWithChargeRefundChargeType(
                LoanTransactionType.CHARGE_REFUND, repaymentJsonCommand.getLoanId(), repaymentJsonCommand, isRecoveryRepayment,
                chargeRefundChargeType);

        Long loanChargeRefundTransactionId = result.getResourceId();
        LoanTransaction newChargeRefundTxn = null;
        for (LoanTransaction chargeRefundTxn : loanCharge.getLoan().getLoanTransactions()) {
            if (loanChargeRefundTransactionId.equals(chargeRefundTxn.getId())) {
                newChargeRefundTxn = chargeRefundTxn;
                final BigDecimal appliedRefundAmount = newChargeRefundTxn.getAmount(loanCharge.getLoan().getCurrency()).getAmount()
                        .multiply(BigDecimal.valueOf(-1));
                final LoanChargePaidBy loanChargePaidByForChargeRefund = new LoanChargePaidBy(newChargeRefundTxn, loanCharge,
                        appliedRefundAmount, installmentNumberIdentified, configurationDomainService.getTaxRoundingMode());
                newChargeRefundTxn.getLoanChargesPaid().add(loanChargePaidByForChargeRefund);
                loanCharge.getLoanChargePaidBySet().add(loanChargePaidByForChargeRefund);
                break;
            }
        }
        if (newChargeRefundTxn != null) {
            businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(newChargeRefundTxn.getLoan()));
        }
        businessEventNotifierService.notifyPostBusinessEvent(new LoanChargeRefundBusinessEvent(newChargeRefundTxn));
        return result;
    }

    @Transactional
    @Override
    public CommandProcessingResult undoWaiveLoanCharge(final JsonCommand command) {

        LoanTransaction loanTransaction = this.loanTransactionRepository.findByIdAndLoanId(command.entityId(), command.getLoanId())
                .orElseThrow(() -> new LoanTransactionNotFoundException(command.entityId(), command.getLoanId()));
        if (!loanTransaction.getTypeOf().getCode().equals(LoanTransactionType.WAIVE_CHARGES.getCode())) {
            throw new InvalidLoanTransactionTypeException("transaction", "undo.waive.charge", "Transaction is not a waive charge type.");
        }
        if (!loanTransaction.isNotReversed()) {
            throw new LoanChargeWaiveCannotBeReversedException(
                    LoanChargeWaiveCannotBeReversedException.LoanChargeWaiveCannotUndoReason.ALREADY_REVERSED, loanTransaction.getId());
        }

        Set<LoanChargePaidBy> loanChargePaidBySet = loanTransaction.getLoanChargesPaid();
        LoanChargePaidBy loanChargePaidBy = loanChargePaidBySet.stream().findFirst().orElseThrow(LoanChargeNotFoundException::new);
        final LoanCharge loanCharge = loanChargePaidBy.getLoanCharge();
        // Validate loan charge is not already paid
        if (loanCharge.isPaid()) {
            throw new LoanChargeWaiveCannotBeReversedException(
                    LoanChargeWaiveCannotBeReversedException.LoanChargeWaiveCannotUndoReason.ALREADY_PAID, loanCharge.getId());
        }

        final Long loanId = loanTransaction.getLoan().getId();
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        // Charges may be waived only when the loan associated with them are
        // active
        if (!loan.getStatus().isActive()) {
            throw new LoanChargeWaiveCannotBeReversedException(
                    LoanChargeWaiveCannotBeReversedException.LoanChargeWaiveCannotUndoReason.LOAN_INACTIVE, loanCharge.getId());
        }
        if (loan.isChargedOff() && !DateUtils.isAfter(loanTransaction.getTransactionDate(), loan.getChargedOffOnDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.transaction.date.cannot.be.earlier.than.charge.off.date",
                    "Undo Loan transaction: " + loanTransaction.getId()
                            + " is not allowed before or on the date when the loan got charged-off",
                    loanTransaction.getId());
        }
        final Map<String, Object> changes = new LinkedHashMap<>();

        businessEventNotifierService.notifyPreBusinessEvent(new LoanWaiveChargeUndoBusinessEvent(loanCharge));

        undoWaivedCharge(changes, loan, loanTransaction, loanChargePaidBy);

        // With excess payment parking, a charge that is due again changes how earlier payments split between
        // installments and the parked excess. Replaying here keeps the loan consistent at once, and an undo that would
        // leave a later sweep or refund of parked excess without funds is refused now rather than by whatever replays
        // the loan next (the overdue penalty job, the next repayment, a foreclosure).
        if (loan.getLoanProductRelatedDetail().isEnableExcessPaymentParking()) {
            reprocessLoanTransactionsService.reprocessTransactions(loan);
            // As after adding a charge: on an installment already due, the charge is settled from the parked excess on
            // that due date. Left open, the installment would be overdue and penalized while the money is parked. A due
            // date before the loan's latest transaction is the exception: no sweep can be dated before that
            // transaction, so the nightly job pays the charge on its run date.
            this.loanAccountDomainService.settleParkedExcessForDueDatesFrom(loan, loanCharge.getEffectiveDueDate(), false);
            this.loanAccountDomainService.setLoanDelinquencyTag(loan, DateUtils.getBusinessLocalDate());
        }

        businessEventNotifierService.notifyPostBusinessEvent(new LoanWaiveChargeUndoBusinessEvent(loanCharge));
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        changes.put("principalPortion", loanTransaction.getPrincipalPortion());
        changes.put("interestPortion", loanTransaction.getInterestPortion());
        changes.put("feeChargesPortion", loanTransaction.getFeeChargesPortion());
        changes.put("penaltyChargesPortion", loanTransaction.getPenaltyChargesPortion());
        changes.put("outstandingLoanBalance", loanTransaction.getOutstandingLoanBalance());
        changes.put("id", loanTransaction.getId());
        changes.put("externalId", loanTransaction.getExternalId());
        changes.put("date", loanTransaction.getTransactionDate());

        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanCharge.getId()) //
                .withEntityExternalId(loanCharge.getExternalId()) //
                .withSubEntityId(loanTransaction.getId()) //
                .withSubEntityExternalId(loanTransaction.getExternalId()) //
                .withLoanId(loanId) //
                .with(changes).build();
    }

    @Transactional
    @Override
    public CommandProcessingResult updateLoanCharge(final Long loanId, final Long loanChargeId, final JsonCommand command) {

        this.loanChargeApiJsonValidator.validateUpdateOfLoanCharge(command.json());

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);

        // Charges may be edited only when the loan associated with them are
        // yet to be approved (are in submitted and pending status)
        if (!loan.getStatus().isSubmittedAndPendingApproval()) {
            throw new LoanChargeCannotBeUpdatedException(
                    LoanChargeCannotBeUpdatedException.LoanChargeCannotBeUpdatedReason.LOAN_NOT_IN_SUBMITTED_AND_PENDING_APPROVAL_STAGE,
                    loanCharge.getId());
        }
        businessEventNotifierService.notifyPreBusinessEvent(new LoanUpdateChargeBusinessEvent(loanCharge));

        loanChargeValidator.validateLoanIsNotClosed(loan, loanCharge);

        final Map<String, Object> changes = new LinkedHashMap<>(3);
        if (loan.getActiveCharges().contains(loanCharge)) {
            final BigDecimal amount = loanChargeService.calculateAmountPercentageAppliedTo(loan, loanCharge);
            final Map<String, Object> loanChargeChanges = loanChargeService.update(command, amount, loanCharge);
            changes.putAll(loanChargeChanges);
            loan.updateSummaryWithTotalFeeChargesDueAtDisbursement(loan.deriveSumTotalOfChargesDueAtDisbursement());
        }

        if (!loanCharge.isDueAtDisbursement()) {
            reprocessLoanTransactionsService.reprocessTransactions(loan);
        } else {
            // reprocess loan schedule based on charge been waived.
            final LoanRepaymentScheduleProcessingWrapper wrapper = new LoanRepaymentScheduleProcessingWrapper();
            wrapper.reprocess(loan.getCurrency(), loan.getDisbursementDate(), loan.getRepaymentScheduleInstallments(),
                    loan.getActiveCharges());
        }

        this.loanRepositoryWrapper.save(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanUpdateChargeBusinessEvent(loanCharge));
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanChargeId) //
                .withEntityExternalId(loanCharge.getExternalId()) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .with(changes) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult waiveLoanCharge(final Long loanId, final Long loanChargeId, final JsonCommand command) {

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        this.loanChargeApiJsonValidator.validateInstallmentChargeTransaction(command.json());
        final ExternalId externalId = externalIdFactory.createFromCommand(command, LoanApiConstants.externalIdParameterName);
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);

        // Charges may be waived only when the loan associated with them are
        // active
        if (!loan.getStatus().isActive()) {
            throw new LoanChargeCannotBeWaivedException(LoanChargeCannotBeWaivedException.LoanChargeCannotBeWaivedReason.LOAN_INACTIVE,
                    loanCharge.getId());
        }

        // validate loan charge is not already paid or waived
        if (loanCharge.isWaived()) {
            throw new LoanChargeCannotBeWaivedException(LoanChargeCannotBeWaivedException.LoanChargeCannotBeWaivedReason.ALREADY_WAIVED,
                    loanCharge.getId());
        } else if (loanCharge.isPaid()) {
            throw new LoanChargeCannotBeWaivedException(LoanChargeCannotBeWaivedException.LoanChargeCannotBeWaivedReason.ALREADY_PAID,
                    loanCharge.getId());
        }
        businessEventNotifierService.notifyPreBusinessEvent(new LoanWaiveChargeBusinessEvent(loanCharge));
        Integer loanInstallmentNumber = null;
        if (loanCharge.isInstalmentFee()) {
            LoanInstallmentCharge chargePerInstallment = null;
            if (!StringUtils.isBlank(command.json())) {
                final LocalDate dueDate = command.localDateValueOfParameterNamed("dueDate");
                final Integer installmentNumber = command.integerValueOfParameterNamed("installmentNumber");
                if (dueDate != null) {
                    chargePerInstallment = loanCharge.getInstallmentLoanCharge(dueDate);
                } else if (installmentNumber != null) {
                    chargePerInstallment = loanCharge.getInstallmentLoanCharge(installmentNumber);
                }
            }
            if (chargePerInstallment == null) {
                chargePerInstallment = loanCharge.getUnpaidInstallmentLoanCharge();
            }
            if (chargePerInstallment.isWaived()) {
                throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason.ALREADY_WAIVED,
                        loanCharge.getId());
            } else if (chargePerInstallment.isPaid()) {
                throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason.ALREADY_PAID,
                        loanCharge.getId());
            }
            loanInstallmentNumber = chargePerInstallment.getRepaymentInstallment().getInstallmentNumber();
        }

        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put(LoanApiConstants.externalIdParameterName, externalId);

        LocalDate recalculateFrom = null;
        ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        Money accruedCharge = Money.zero(loan.getCurrency());
        if (loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            Collection<LoanChargePaidByData> chargePaidByCollection = this.loanChargeReadPlatformService
                    .retrieveLoanChargesPaidBy(loanCharge.getId(), LoanTransactionType.ACCRUAL, loanInstallmentNumber);
            for (LoanChargePaidByData chargePaidByData : chargePaidByCollection) {
                accruedCharge = accruedCharge.plus(chargePaidByData.getAmount());
            }
        }

        loanChargeValidator.validateLoanIsNotClosed(loan, loanCharge);
        LocalDate transactionDate = command.localDateValueOfParameterNamed(LoanApiConstants.transactionDateParamName);
        if (transactionDate == null) {
            transactionDate = DateUtils.getLocalDateOfTenant();
        }
        final LoanTransaction waiveTransaction = waiveLoanCharge(loan, loanCharge, changes, loanInstallmentNumber, scheduleGeneratorDTO,
                accruedCharge, externalId, transactionDate);

        if (loan.isInterestBearingAndInterestRecalculationEnabled()
                && DateUtils.isBefore(loanCharge.getDueLocalDate(), DateUtils.getBusinessLocalDate())) {
            loanAccrualsProcessingService.reprocessExistingAccruals(loan, true);
            loanAccrualsProcessingService.processIncomePostingAndAccruals(loan, true);
        }

        this.loanTransactionRepository.saveAndFlush(waiveTransaction);
        this.loanRepositoryWrapper.save(loan);

        loanJournalEntryPoster.postJournalEntriesForLoanTransaction(waiveTransaction, false, false);

        // For NPA loans with periodic accrual accounting, create ACCRUAL_WRITEOFF transaction for waived charges
        createAccrualWriteoffForWaivedCharges(loan, waiveTransaction);

        this.loanAccountDomainService.setLoanDelinquencyTag(loan, DateUtils.getBusinessLocalDate());
        businessEventNotifierService.notifyPostBusinessEvent(new LoanWaiveChargeBusinessEvent(loanCharge));
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanChargeId) //
                .withEntityExternalId(loanCharge.getExternalId()) //
                .withSubEntityId(waiveTransaction.getId()) //
                .withSubEntityExternalId(waiveTransaction.getExternalId()) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .with(changes) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult deleteLoanCharge(final Long loanId, final Long loanChargeId, final JsonCommand command) {

        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);

        // Charges may be deleted only when the loan associated with them are
        // yet to be approved (are in submitted and pending status)
        if (!loan.getStatus().isSubmittedAndPendingApproval()) {
            throw new LoanChargeCannotBeDeletedException(
                    LoanChargeCannotBeDeletedException.LoanChargeCannotBeDeletedReason.LOAN_NOT_IN_SUBMITTED_AND_PENDING_APPROVAL_STAGE,
                    loanCharge.getId());
        }
        businessEventNotifierService.notifyPreBusinessEvent(new LoanDeleteChargeBusinessEvent(loanCharge));

        loanChargeValidator.validateLoanIsNotClosed(loan, loanCharge);
        loanChargeValidator.validateLoanChargeIsNotWaived(loan, loanCharge);
        reprocessLoanTransactionsService.removeLoanCharge(loan, loanCharge);
        this.loanRepositoryWrapper.save(loan);
        businessEventNotifierService.notifyPostBusinessEvent(new LoanDeleteChargeBusinessEvent(loanCharge));
        return new CommandProcessingResultBuilder() //
                .withCommandId(command.commandId()) //
                .withEntityId(loanChargeId) //
                .withEntityExternalId(loanCharge.getExternalId()) //
                .withOfficeId(loan.getOfficeId()) //
                .withClientId(loan.getClientId()) //
                .withGroupId(loan.getGroupId()) //
                .withLoanId(loanId) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult payLoanCharge(final Long loanId, Long loanChargeId, final JsonCommand command,
            final boolean isChargeIdIncludedInJson) {

        boolean isAccountTransfer = !command.parameterExists("isAccountTransfer")
                || command.booleanPrimitiveValueOfParameterNamed("isAccountTransfer");
        this.loanChargeApiJsonValidator.validateChargePaymentTransaction(command.json(), isChargeIdIncludedInJson);
        if (isChargeIdIncludedInJson) {
            loanChargeId = command.longValueOfParameterNamed("chargeId");
        }
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);
        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);
        final ExternalId externalId = externalIdFactory.createFromCommand(command, LoanApiConstants.externalIdParameterName);

        // Charges may be waived only when the loan associated with them are
        // active
        if (!loan.getStatus().isActive()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason.LOAN_INACTIVE,
                    loanCharge.getId());
        }

        if (!loanCharge.isActive()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason.CHARGE_INACTIVE,
                    loanCharge.getId());
        }

        // validate loan charge is not already paid or waived
        if (loanCharge.isWaived()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason.ALREADY_WAIVED,
                    loanCharge.getId());
        } else if (loanCharge.isPaid()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason.ALREADY_PAID,
                    loanCharge.getId());
        }

        if (isAccountTransfer && !loanCharge.getChargePaymentMode().isPaymentModeAccountTransfer()) {
            throw new LoanChargeCannotBePayedException(
                    LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason.CHARGE_NOT_ACCOUNT_TRANSFER, loanCharge.getId());
        }

        final LocalDate transactionDate = command.localDateValueOfParameterNamed("transactionDate");

        final Locale locale = command.extractLocale();
        final DateTimeFormatter fmt = DateTimeFormatter.ofPattern(command.dateFormat()).withLocale(locale);
        Integer loanInstallmentNumber = null;
        BigDecimal amount = loanCharge.amountOutstanding();
        if (loanCharge.isInstalmentFee()) {
            LoanInstallmentCharge chargePerInstallment = null;
            final LocalDate dueDate = command.localDateValueOfParameterNamed("dueDate");
            final Integer installmentNumber = command.integerValueOfParameterNamed("installmentNumber");
            if (dueDate != null) {
                chargePerInstallment = loanCharge.getInstallmentLoanCharge(dueDate);
            } else if (installmentNumber != null) {
                chargePerInstallment = loanCharge.getInstallmentLoanCharge(installmentNumber);
            }
            if (chargePerInstallment == null) {
                chargePerInstallment = loanCharge.getUnpaidInstallmentLoanCharge();
            }
            if (chargePerInstallment.isWaived()) {
                throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason.ALREADY_WAIVED,
                        loanCharge.getId());
            } else if (chargePerInstallment.isPaid()) {
                throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason.ALREADY_PAID,
                        loanCharge.getId());
            }
            loanInstallmentNumber = chargePerInstallment.getRepaymentInstallment().getInstallmentNumber();
            amount = chargePerInstallment.getAmountOutstanding();
        }
        if (isAccountTransfer) {
            final PortfolioAccountData portfolioAccountData = this.accountAssociationsReadPlatformService
                    .retriveLoanLinkedAssociation(loanId);
            if (portfolioAccountData == null) {
                final String errorMessage = "Charge with id:" + loanChargeId + " requires linked savings account for payment";
                throw new LinkedAccountRequiredException("loanCharge.pay", errorMessage, loanChargeId);
            }
            final SavingsAccount fromSavingsAccount = null;
            final boolean isRegularTransaction = true;
            final boolean isExceptionForBalanceCheck = false;
            final AccountTransferDTO accountTransferDTO = new AccountTransferDTO(transactionDate, amount, PortfolioAccountType.SAVINGS,
                    PortfolioAccountType.LOAN, portfolioAccountData.getId(), loanId, "Loan Charge Payment", locale, fmt, null, null,
                    LoanTransactionType.CHARGE_PAYMENT.getValue(), loanChargeId, loanInstallmentNumber,
                    AccountTransferType.CHARGE_PAYMENT.getValue(), null, null, externalId, null, null, fromSavingsAccount,
                    isRegularTransaction, isExceptionForBalanceCheck);
            Long transferTransactionId = this.accountTransfersWritePlatformService.transferFunds(accountTransferDTO);
            AccountTransferDetails transferDetails = this.accountTransferDetailRepository.findById(transferTransactionId)
                    .orElseThrow(() -> new AccountTransferNotFoundException(transferTransactionId));
            LoanTransaction loanTransaction = transferDetails.getAccountTransferTransactions().get(0).getToLoanTransaction();
            businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
            return new CommandProcessingResultBuilder() //
                    .withCommandId(command.commandId()) //
                    .withEntityId(loanChargeId) //
                    .withEntityExternalId(loanCharge.getExternalId()) //
                    .withSubEntityId(loanTransaction.getId()) //
                    .withSubEntityExternalId(loanTransaction.getExternalId()) //
                    .withOfficeId(loan.getOfficeId()) //
                    .withClientId(loan.getClientId()) //
                    .withGroupId(loan.getGroupId()) //
                    .withLoanId(loanId) //
                    .withSavingsId(portfolioAccountData.getId()).build();
        } else {
            PaymentDetail paymentDetail = paymentDetailWritePlatformService.createPaymentDetail(command, null);
            String noteText = command.stringValueOfParameterNamedAllowingNull("note");
            LoanTransaction loanTransaction = this.loanAccountDomainService.makeChargePayment(loan, loanChargeId, transactionDate, amount,
                    paymentDetail, noteText, externalId, LoanTransactionType.CHARGE_PAYMENT.getValue(), null, isAccountTransfer);
            businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
            return new CommandProcessingResultBuilder() //
                    .withCommandId(command.commandId()) //
                    .withEntityId(loanChargeId) //
                    .withEntityExternalId(loanCharge.getExternalId()) //
                    .withSubEntityId(loanTransaction.getId()) //
                    .withSubEntityExternalId(loanTransaction.getExternalId()) //
                    .withOfficeId(loan.getOfficeId()) //
                    .withClientId(loan.getClientId()) //
                    .withGroupId(loan.getGroupId()) //
                    .withLoanId(loanId) //
                    .build();
        }
    }

    @Transactional
    @Override
    public CommandProcessingResult adjustmentForLoanCharge(Long loanId, Long loanChargeId, JsonCommand command) {
        this.loanChargeApiJsonValidator.validateLoanChargeAdjustmentRequest(loanId, loanChargeId, command.json());

        final LoanCharge loanCharge = retrieveLoanChargeBy(loanId, loanChargeId);
        final LocalDate transactionDate = DateUtils.getBusinessLocalDate();
        final BigDecimal transactionAmount = command.bigDecimalValueOfParameterNamed("amount");
        final ExternalId externalId = externalIdFactory.createFromCommand(command, "externalId");
        final String locale = command.locale();

        Map<String, Object> changes = new HashMap<>();
        changes.put("externalId", externalId);
        changes.put("amount", transactionAmount);
        changes.put("transactionDate", transactionDate);
        changes.put("locale", locale);

        loanChargeAdjustmentEntranceValidation(loanCharge, transactionAmount);
        final Loan loan = loanAssembler.assembleFrom(loanId);

        final CommandProcessingResultBuilder commandProcessingResultBuilder = new CommandProcessingResultBuilder();
        PaymentDetail paymentDetail = this.paymentDetailWritePlatformService.createPaymentDetail(command, changes);
        if (paymentDetail != null) {
            paymentDetail = this.paymentDetailWritePlatformService.persistPaymentDetail(paymentDetail);
        }
        LoanTransaction loanTransaction = applyChargeAdjustment(loan, loanCharge, transactionAmount, transactionDate, externalId,
                paymentDetail);

        // Update loan transaction on repayment.
        loanAccountDomainService.updateAndSaveLoanCollateralTransactionsForIndividualAccounts(loan, loanTransaction);

        final String noteText = command.stringValueOfParameterNamed("note");
        if (StringUtils.isNotBlank(noteText)) {
            final Note note = Note.loanNote(loan, noteText);
            changes.put("note", noteText);
            this.noteRepository.save(note);
        }

        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        businessEventNotifierService.notifyPostBusinessEvent(new LoanChargeAdjustmentPostBusinessEvent(loanTransaction));

        return commandProcessingResultBuilder.withCommandId(command.commandId()) //
                .withLoanId(loanId) //
                .withEntityId(loanChargeId) //
                .withEntityExternalId(loanCharge.getExternalId()) //
                .withSubEntityId(loanTransaction.getId()) //
                .withSubEntityExternalId(loanTransaction.getExternalId()) //
                .with(changes) //
                .build();
    }

    @Transactional
    @Override
    public CommandProcessingResult deactivateOverdueLoanCharge(Long loanId, JsonCommand command) {
        LocalDate fromDueDate = command.dateValueOfParameterNamed("dueDate");

        Loan loan = loanAssembler.assembleFrom(loanId);
        // Replay only open, non-charged-off cumulative loans (the guards the other reprocess sites in this class
        // apply; a progressive replay would also drop the additional penalty bucket and rewrite the saved interest
        // model). Other loans keep the deactivate-only behavior.
        final boolean replay = deactivateOverdueLoanChargesFrom(loan, fromDueDate) && loan.isOpen() && !loan.isChargedOff()
                && loan.isCumulativeSchedule();
        if (replay) {
            replayTransactionsAfterOverduePenaltyDeactivation(loan);
            realignAdditionalPenaltyInstallment(loan);
            loanLifecycleStateMachine.determineAndTransition(loan, loan.getLastUserTransactionDate());
        }
        loanRepositoryWrapper.saveAndFlush(loan);
        if (replay) {
            loanAccountDomainService.setLoanDelinquencyTag(loan, DateUtils.getBusinessLocalDate());
            businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
        }

        final CommandProcessingResultBuilder commandProcessingResultBuilder = new CommandProcessingResultBuilder();
        return commandProcessingResultBuilder.withLoanId(loanId) //
                .withEntityId(loanId) //
                .withEntityExternalId(loan.getExternalId()) //
                .build();
    }

    /**
     * Deactivates active overdue-installment penalty charges dated on/after {@code fromDueDate}, clears the related
     * accrued-penalty markers and reverses accrual transactions on/after that date. Shared by the
     * {@code deactivateOverdue} command and the backdated-transaction penalty recalculation. Returns {@code true} when
     * at least one charge was deactivated, so callers can replay the transactions and refresh the summary. An
     * accrual-only reversal needs no replay: adjustLoanTransaction re-derives accrual state itself and plain accrual
     * transactions are not part of the reprocessing set.
     */
    private boolean deactivateOverdueLoanChargesFrom(final Loan loan, final LocalDate fromDueDate) {
        List<LoanCharge> loanCharges = loanChargeRepository.findByLoanIdAndFromDueDate(loan.getId(), fromDueDate);
        // Only active overdue-installment penalties are eligible for deactivation; the query also returns fees and
        // already-inactive charges (and the same charge may have been deactivated by the ineligible-installments pass),
        // which inactivateOverdueLoanCharge would reject.
        final List<LoanCharge> chargesToDeactivate = loanCharges.stream().filter(LoanCharge::isActive)
                .filter(LoanCharge::isOverdueInstallmentCharge).toList();
        chargesToDeactivate.forEach(this::inactivateOverdueLoanCharge);

        List<LoanRepaymentScheduleInstallment> repaymentScheduleInstallments = loan
                .getRepaymentScheduleInstallments(si -> DateUtils.isDateInRangeInclusive(fromDueDate, si.getFromDate(), si.getDueDate())
                        || DateUtils.isAfter(si.getFromDate(), fromDueDate));
        repaymentScheduleInstallments.forEach(si -> si.setPenaltyAccrued(null));
        List<LoanTransaction> accrualsToReverse = loan.getLoanTransactions(
                tx -> tx.isNotReversed() && DateUtils.isAfterInclusive(tx.getTransactionDate(), fromDueDate) && tx.isAccrualRelated());
        accrualsToReverse.forEach(tx -> loanAdjustmentService.adjustLoanTransaction(loan, tx,
                LoanAdjustmentParameter.builder().transactionDate(tx.getTransactionDate()).build(), null, new HashMap<>()));
        return !chargesToDeactivate.isEmpty();
    }

    @Transactional
    @Override
    public void reconcileOverduePenaltiesAsOf(final Long loanId, final LocalDate asOfDate) {
        final Loan loan = loanAssembler.assembleFrom(loanId);
        if (!loan.isOpen() || loan.isChargedOff()) {
            return;
        }
        // Remove penalties for installments not yet past their wait-period trigger (e.g. COB may have posted early).
        boolean anyDeactivated = deactivateOverduePenaltiesForIneligibleInstallments(loan, asOfDate);
        // Reverse penalties applied after an installment's payoff date once its principal+interest+fees are fully paid
        // (e.g. a matured loan whose principal was cleared but COB kept accruing penalties into the additional bucket).
        anyDeactivated |= deactivatePostPayoffOverduePenalties(loan);
        // Remove penalties dated after the target date (excess applied beyond it, e.g. by COB or by recurring periods
        // up to today) so the loan reflects exactly the penalties due up to the target date...
        anyDeactivated |= deactivateOverdueLoanChargesFrom(loan, asOfDate.plusDays(1));
        if (anyDeactivated && loan.isCumulativeSchedule()) {
            // A replay is guaranteed below (the re-apply's own reprocess, or the explicit one after it), and a replay
            // reallocates payments against the active charges only — reset the deactivated charges' paid markers now
            // so their rows agree with the replayed allocations instead of double-counting the money.
            resetPaidAmountOnInactiveOverduePenalties(loan);
        }
        loanRepositoryWrapper.saveAndFlush(loan);
        // ...then apply any penalties that are due up to the target date but not yet applied, computing the overdue
        // set before any redistribution (redistributing first could mark a historically-overdue installment as paid
        // and hide it from the re-apply). NPA loans are not skipped in the transaction context.
        final boolean skipNpaLoans = false;
        final Collection<OverdueLoanScheduleData> overdueInstallments = loanReadPlatformService.retrieveAllOverdueInstallmentsForLoan(loan,
                asOfDate);
        final boolean applied = applyOverdueChargesForLoan(loanId, overdueInstallments, skipNpaLoans, asOfDate);
        final Loan reconciledLoan = loanAssembler.assembleFrom(loanId);
        boolean reprocessed = false;
        boolean paidMarkersReset = false;
        // Deactivation only flips the charges inactive; when the re-apply did not replay (nothing to add, or it
        // skipped the loan), redistribute here so the installments' penalty portions and the summary reflect the
        // remaining active charges. Then re-check the post-payoff pass: the redistribution itself can pay off an
        // installment, making penalties dated after its payoff reversible only now. Cumulative schedules only — a
        // progressive replay would drop the additional penalty bucket and rewrite the saved interest model.
        if (reconciledLoan.isCumulativeSchedule()) {
            if (applied) {
                // The re-apply's interest-recalculation branch can deactivate further post-maturity penalties during
                // schedule regeneration (bypassing inactivateOverdueLoanCharge) before its replay; that replay already
                // reallocated their money, so align their paid markers with it here.
                paidMarkersReset = resetPaidAmountOnInactiveOverduePenalties(reconciledLoan);
            }
            boolean replayRequired = anyDeactivated && !applied;
            while (true) {
                if (replayRequired) {
                    replayTransactionsAfterOverduePenaltyDeactivation(reconciledLoan);
                    reprocessed = true;
                }
                if (!deactivatePostPayoffOverduePenalties(reconciledLoan)) {
                    break;
                }
                replayRequired = true;
            }
        }
        // Realign the post-maturity penalty bucket's due date to the latest penalty that actually remains, so a
        // backdated reversal shrinks the schedule row (e.g. 24th -> 6th) instead of leaving it at the date COB had
        // extended it to; drop the bucket entirely when no post-maturity penalty remains.
        final boolean realigned = realignAdditionalPenaltyInstallment(reconciledLoan);
        if (reprocessed || realigned || paidMarkersReset) {
            loanRepositoryWrapper.saveAndFlush(reconciledLoan);
        }
        // Deliberately no status transition, delinquency retag or balance event here: this method runs inside the
        // pre-transaction hook of a repayment / charge payment / foreclosure, and the enclosing operation derives
        // status, delinquency and events itself after processing. Transitioning mid-hook can close the loan and fail
        // the enclosing operation's active-status validation, and a balance event on a transiently-closed loan
        // triggers closure accruals for a loan the next step re-opens.
    }

    /**
     * After a deactivation/reversal (e.g. a backdated payment), realigns the post-maturity penalty "additional"
     * installment so the schedule reflects the penalties that actually remain: sets its due date to the latest
     * remaining active overdue penalty (shrinking the COB-extended date, e.g. 24th -> 6th), or removes the bucket and
     * reprocesses when no post-maturity penalty is left. Returns {@code true} when the schedule was changed.
     */
    private boolean realignAdditionalPenaltyInstallment(final Loan loan) {
        final List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        LoanRepaymentScheduleInstallment additional = null;
        LocalDate lastNormalDueDate = null;
        for (final LoanRepaymentScheduleInstallment installment : installments) {
            if (installment.isRecalculatedInterestComponent()) {
                continue;
            }
            if (installment.isAdditional()) {
                additional = installment;
            } else if (installment.getDueDate() != null
                    && (lastNormalDueDate == null || DateUtils.isAfter(installment.getDueDate(), lastNormalDueDate))) {
                lastNormalDueDate = installment.getDueDate();
            }
        }
        if (additional == null || lastNormalDueDate == null) {
            return false;
        }
        LocalDate latestPenaltyDate = null;
        for (final LoanCharge loanCharge : loan.getCharges()) {
            if (!loanCharge.isActive() || !loanCharge.isOverdueInstallmentCharge() || loanCharge.getDueLocalDate() == null) {
                continue;
            }
            if (DateUtils.isAfter(loanCharge.getDueLocalDate(), lastNormalDueDate)
                    && (latestPenaltyDate == null || DateUtils.isAfter(loanCharge.getDueLocalDate(), latestPenaltyDate))) {
                latestPenaltyDate = loanCharge.getDueLocalDate();
            }
        }
        if (latestPenaltyDate == null) {
            // No active post-maturity penalty remains. The bucket may still hold inactive (reversed) charge
            // allocations whose LoanInstallmentCharge rows point at this installment (deactivation only flips
            // active=false, it does not drop allocations), so removing the installment here would orphan those rows.
            // Leave it in place (it renders zero penalty) rather than risk a stale-entity / FK issue.
            return false;
        }
        if (!DateUtils.isEqual(latestPenaltyDate, additional.getDueDate())) {
            additional.updateDueDate(latestPenaltyDate);
            return true;
        }
        return false;
    }

    /**
     * Deactivates active overdue-installment penalties whose triggering installment is not yet penalize-able as of
     * {@code asOfDate}. Evaluated per charge via
     * {@link LoanCharge#isOverdueInstallmentPenaltyTriggeredAsOf(LocalDate)}, not via the enumerated
     * overdue-installment set (which excludes {@code obligationsMet} / {@code additional} installments). That exclusion
     * would wrongly remove post-maturity penalties bucketed in the additional installment while their triggering
     * installment is fully paid. Returns {@code true} when at least one charge was deactivated.
     */
    private boolean deactivateOverduePenaltiesForIneligibleInstallments(final Loan loan, final LocalDate asOfDate) {
        boolean anyDeactivated = false;
        for (final LoanCharge loanCharge : List.copyOf(loan.getCharges())) {
            if (!loanCharge.isActive() || !loanCharge.hasLinkedOverdueInstallment()) {
                continue;
            }
            if (!loanCharge.isOverdueInstallmentPenaltyTriggeredAsOf(asOfDate)) {
                inactivateOverdueLoanCharge(loanCharge);
                anyDeactivated = true;
            }
        }
        return anyDeactivated;
    }

    /**
     * Reverses overdue-installment penalties dated after their triggering installment's payoff date, for installments
     * whose principal+interest+fees are fully paid. Once an installment's non-penalty obligation is settled there is
     * nothing left to penalize, so any penalty applied for a later date (e.g. by a COB run after the payoff) is
     * deactivated. Penalties dated on/before the payoff (the genuinely-overdue window) are kept. Returns {@code true}
     * when at least one charge was deactivated.
     */
    private boolean deactivatePostPayoffOverduePenalties(final Loan loan) {
        boolean anyDeactivated = false;
        final MonetaryCurrency currency = loan.getCurrency();
        for (final LoanCharge loanCharge : List.copyOf(loan.getCharges())) {
            if (!loanCharge.isActive() || !loanCharge.hasLinkedOverdueInstallment()) {
                continue;
            }
            final LoanRepaymentScheduleInstallment triggeringInstallment = loanCharge.getOverdueInstallmentCharge().getInstallment();
            final Money nonPenaltyOutstanding = triggeringInstallment.getPrincipalOutstanding(currency)
                    .plus(triggeringInstallment.getInterestOutstanding(currency))
                    .plus(triggeringInstallment.getFeeChargesOutstanding(currency));
            if (nonPenaltyOutstanding.isGreaterThanZero()) {
                continue;
            }
            final LocalDate payoffDate = triggeringInstallment.getObligationsMetOnDate();
            if (payoffDate == null) {
                continue;
            }
            // Wait-period aware, consistent with how penalties are triggered/applied: reverse a penalty when the
            // installment was paid off before it ever became penalize-able (paid within the penalty wait period), or
            // when the penalty accrued for a date after the payoff (no outstanding obligation remained to penalize).
            // Penalties dated inside the genuinely-overdue window (trigger date .. payoff date) are kept.
            if (!loanCharge.isOverdueInstallmentPenaltyTriggeredAsOf(payoffDate)
                    || DateUtils.isAfter(loanCharge.getDueLocalDate(), payoffDate)) {
                inactivateOverdueLoanCharge(loanCharge);
                anyDeactivated = true;
            }
        }
        return anyDeactivated;
    }

    @Transactional
    @Override
    public void recalculateOverduePenaltiesAfterBackdatedTransaction(final Long loanId, final LocalDate transactionDate) {
        final Loan loan = loanAssembler.assembleFrom(loanId);
        // Scoped to cumulative-schedule loans (the only schedule type this feature supports). NOTE: for progressive
        // loans the pre-transaction reconcile still removes penalties dated after the (backdated) transaction date, but
        // this recompute is skipped, so those periods are only re-applied by the next "Apply penalty to overdue loans"
        // COB run. Progressive support would require recomputing here too.
        if (!loan.isOpen() || loan.isChargedOff() || !loan.isCumulativeSchedule()) {
            return;
        }
        // The pre-transaction reconcile removed penalties dated after the transaction date; re-apply penalties through
        // the business date so the periods after the transaction date are recomputed on the new (reduced) outstanding.
        final boolean skipNpaLoans = false;
        applyOverdueChargesForLoanByLoanId(loanId, skipNpaLoans, DateUtils.getBusinessLocalDate());
    }

    /**
     * Resets the paid-amount markers on inactive overdue-installment penalties. A transaction replay reallocates
     * payments against the active charges only, which would leave a just-deactivated charge's amountPaid pointing at
     * money the replay moves elsewhere — call this only when a replay follows (or has just run) in the same
     * transaction. Returns {@code true} when at least one charge was reset.
     */
    private boolean resetPaidAmountOnInactiveOverduePenalties(final Loan loan) {
        final MonetaryCurrency currency = loan.getCurrency();
        final List<LoanCharge> staleCharges = loan.getCharges().stream()
                .filter(charge -> !charge.isActive() && charge.isOverdueInstallmentCharge() && charge.isPaidOrPartiallyPaid(currency))
                .toList();
        staleCharges.forEach(charge -> charge.resetPaidAmount(currency));
        return !staleCharges.isEmpty();
    }

    private void replayTransactionsAfterOverduePenaltyDeactivation(final Loan loan) {
        resetPaidAmountOnInactiveOverduePenalties(loan);
        reprocessLoanTransactionsService.reprocessTransactions(loan);
    }

    private void inactivateOverdueLoanCharge(LoanCharge loanCharge) {
        if (!loanCharge.getChargeTimeType().isOverdueInstallment()) {
            throw new LoanChargeDeactivationException("loan.charge.deactivate.invalid.charge.type",
                    "Loan charge is not an overdue installment charge");
        }

        if (!loanCharge.isActive()) {
            throw new LoanChargeDeactivationException("loan.charge.deactivate.invalid.status", "Loan charge is not active");
        }

        loanCharge.setActive(false);
        loanChargeRepository.saveAndFlush(loanCharge);

        businessEventNotifierService.notifyPostBusinessEvent(new LoanUpdateChargeBusinessEvent(loanCharge));
    }

    @Transactional
    @Override
    public void applyOverdueChargesForLoan(final Long loanId, Collection<OverdueLoanScheduleData> overdueLoanScheduleDataList) {
        // Scheduled/administrative application (COB job): whether NPA loans are skipped is controlled by the
        // "skip-npa-loans-for-overdue-penalty" global configuration (enabled by default = skip). Penalties posted
        // through today.
        boolean skipNpaLoans = this.configurationDomainService.isSkipNpaLoansForOverduePenaltyEnabled();
        applyOverdueChargesForLoan(loanId, overdueLoanScheduleDataList, skipNpaLoans, DateUtils.getBusinessLocalDate());
    }

    /**
     * Returns {@code true} when the loan was processed (installments charged and the schedule redistributed via
     * reprocess or interest recalculation), {@code false} when the loan was skipped entirely.
     */
    private boolean applyOverdueChargesForLoan(final Long loanId, Collection<OverdueLoanScheduleData> overdueLoanScheduleDataList,
            final boolean skipNpaLoans, final LocalDate asOfDate) {
        if (overdueLoanScheduleDataList.isEmpty()) {
            log.info("Apply overdue charges for loan {}: skipping, no overdue installments to process", loanId);
            return false;
        }
        log.info("Apply overdue charges for loan {}: starting, {} overdue installment(s) to process", loanId,
                overdueLoanScheduleDataList.size());

        Loan loan = this.loanAssembler.assembleFrom(loanId);
        if (loan.isChargedOff()) {
            log.warn("Apply overdue charges for loan {}: skipping, loan is charged-off", loanId);
            return false;
        }
        if (skipNpaLoans && loan.isNpa()) {
            log.warn("Apply overdue charges for loan {}: skipping, loan is classified as NPA", loanId);
            return false;
        }
        Optional<Charge> optPenaltyCharge = loan.getLoanProduct().getCharges().stream()
                .filter((e) -> ChargeTimeType.OVERDUE_INSTALLMENT.getValue().equals(e.getChargeTimeType()) && e.isLoanCharge()).findFirst();
        if (optPenaltyCharge.isEmpty()) {
            log.info("Apply overdue charges for loan {}: skipping, loan product has no overdue-installment charge defined", loanId);
            return false;
        }
        final Charge penaltyCharge = optPenaltyCharge.get();
        final BigDecimal maxCumulativePenaltyCap = penaltyCharge.getMaxCumulativePenaltyCap();
        BigDecimal remainingCumulativePenaltyCap = null;
        if (maxCumulativePenaltyCap != null) {
            final BigDecimal alreadyApplied = calculateExistingPenaltyAmountForCharge(loan, penaltyCharge);
            remainingCumulativePenaltyCap = maxCumulativePenaltyCap.subtract(alreadyApplied);
            if (remainingCumulativePenaltyCap.compareTo(BigDecimal.ZERO) <= 0) {
                log.info("Apply overdue charges for loan {}: skipping, cumulative penalty cap already reached (cap={}, alreadyApplied={})",
                        loanId, maxCumulativePenaltyCap, alreadyApplied);
                return false;
            }
        }
        boolean runInterestRecalculation = false;
        LocalDate recalculateFrom = DateUtils.getBusinessLocalDate();
        LocalDate lastChargeDate = null;
        int installmentsProcessed = 0;
        for (final OverdueLoanScheduleData overdueInstallment : overdueLoanScheduleDataList) {

            final JsonElement parsedCommand = this.fromApiJsonHelper.parse(overdueInstallment.toString());
            final JsonCommand command = JsonCommand.from(overdueInstallment.toString(), parsedCommand, this.fromApiJsonHelper, null, null,
                    null, null, null, loanId, null, null, null, null, null, null, null, null);

            if (remainingCumulativePenaltyCap != null && remainingCumulativePenaltyCap.compareTo(BigDecimal.ZERO) <= 0) {
                break;
            }
            LoanOverdueDTO overdueDTO = applyChargeToOverdueLoanInstallment(loan, overdueInstallment.getChargeId(),
                    overdueInstallment.getPeriodNumber(), command, remainingCumulativePenaltyCap, asOfDate);

            loan = overdueDTO.getLoan();
            remainingCumulativePenaltyCap = overdueDTO.getRemainingCumulativePenaltyCap();
            runInterestRecalculation = runInterestRecalculation || overdueDTO.isRunInterestRecalculation();
            if (DateUtils.isAfter(recalculateFrom, overdueDTO.getRecalculateFrom())) {
                recalculateFrom = overdueDTO.getRecalculateFrom();
            }
            if (lastChargeDate == null || DateUtils.isAfter(overdueDTO.getLastChargeAppliedDate(), lastChargeDate)) {
                lastChargeDate = overdueDTO.getLastChargeAppliedDate();
            }
            installmentsProcessed++;
            if (remainingCumulativePenaltyCap != null && remainingCumulativePenaltyCap.compareTo(BigDecimal.ZERO) <= 0) {
                log.info("Apply overdue charges for loan {}: cumulative penalty cap reached after processing {} installment(s)", loanId,
                        installmentsProcessed);
                break;
            }
        }
        if (loan != null) {
            boolean reprocessRequired = true;
            LocalDate recalculatedTill = loan.fetchInterestRecalculateFromDate();
            if (DateUtils.isAfter(recalculateFrom, recalculatedTill)) {
                recalculateFrom = recalculatedTill;
            }

            if (loan.isInterestBearingAndInterestRecalculationEnabled()) {
                if (runInterestRecalculation && loan.isFeeCompoundingEnabledForInterestRecalculation()) {
                    loan = runScheduleRecalculation(loan, recalculateFrom);
                    // Even when the schedule is regenerated via interest-recalculation, we still need the synthetic
                    // post-maturity additional installment for displaying penalties dated after the last real due date.
                    addInstallmentIfPenaltyAppliedAfterLastDueDate(loan, lastChargeDate);
                    reprocessRequired = false;
                }
                this.loanWritePlatformService.updateOriginalSchedule(loan);
            }

            if (reprocessRequired) {
                addInstallmentIfPenaltyAppliedAfterLastDueDate(loan, lastChargeDate);
                if (loan.isProgressiveSchedule() && ((loan.hasChargeOffTransaction() && loan.hasAccelerateChargeOffStrategy())
                        || loan.hasContractTerminationTransaction())) {
                    final ScheduleGeneratorDTO scheduleGeneratorDTO = loanUtilService.buildScheduleGeneratorDTO(loan, null);
                    loanScheduleService.regenerateRepaymentSchedule(loan, scheduleGeneratorDTO);
                }
                reprocessLoanTransactionsService.reprocessTransactions(loan);
                loan = loanAccountService.saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
            }

            if (loan.isInterestBearingAndInterestRecalculationEnabled() && runInterestRecalculation
                    && loan.isFeeCompoundingEnabledForInterestRecalculation()) {
                loanAccrualsProcessingService.processAccrualsOnInterestRecalculation(loan, true, true);
            }
            this.loanAccountDomainService.setLoanDelinquencyTag(loan, DateUtils.getBusinessLocalDate());
            log.info(
                    "Apply overdue charges for loan {}: completed, installmentsProcessed={}, runInterestRecalculation={}, reprocessRequired={}",
                    loanId, installmentsProcessed, runInterestRecalculation, reprocessRequired);
        }
        return true;
    }

    @Transactional
    @Override
    public CommandProcessingResult applyOverdueChargesForLoanByLoanId(final Long loanId) {
        // On-demand application via API: whether NPA loans are skipped is controlled by the
        // "skip-npa-loans-for-overdue-penalty" global configuration (enabled by default = skip).
        boolean skipNpaLoans = this.configurationDomainService.isSkipNpaLoansForOverduePenaltyEnabled();
        return applyOverdueChargesForLoanByLoanId(loanId, skipNpaLoans);
    }

    @Transactional
    @Override
    public CommandProcessingResult applyOverdueChargesForLoanByLoanId(final Long loanId, final boolean skipNpaLoans) {
        return applyOverdueChargesForLoanByLoanId(loanId, skipNpaLoans, DateUtils.getBusinessLocalDate());
    }

    @Transactional
    @Override
    public CommandProcessingResult applyOverdueChargesForLoanByLoanId(final Long loanId, final boolean skipNpaLoans,
            final LocalDate asOfDate) {
        Loan loan = this.loanAssembler.assembleFrom(loanId);
        final Collection<OverdueLoanScheduleData> overdueLoanScheduleDataList = loanReadPlatformService
                .retrieveAllOverdueInstallmentsForLoan(loan, asOfDate);
        if (overdueLoanScheduleDataList.isEmpty()) {
            log.debug("No overdue installments to apply penalty charges for loan {} as of {}", loanId, asOfDate);
        } else {
            log.info("Applying overdue penalty charges for loan {} as of {}, {} overdue installment(s)", loanId, asOfDate,
                    overdueLoanScheduleDataList.size());
            applyOverdueChargesForLoan(loanId, overdueLoanScheduleDataList, skipNpaLoans, asOfDate);
        }
        return new CommandProcessingResultBuilder().withLoanId(loanId).build();
    }

    @Transactional(readOnly = true)
    @Override
    public BigDecimal calculateUnappliedOverduePenaltyAmountTillDate(final Loan loan, final LocalDate asOfDate) {
        if (!loan.isOpen() || loan.isChargedOff()) {
            return BigDecimal.ZERO;
        }
        final Collection<OverdueLoanScheduleData> overdueLoanScheduleDataList = loanReadPlatformService
                .retrieveAllOverdueInstallmentsForLoan(loan, asOfDate);
        if (overdueLoanScheduleDataList.isEmpty()) {
            return BigDecimal.ZERO;
        }
        final Long penaltyChargeId = overdueLoanScheduleDataList.stream().findFirst().map(OverdueLoanScheduleData::getChargeId)
                .orElse(null);
        if (penaltyChargeId == null) {
            return BigDecimal.ZERO;
        }
        final Charge penaltyCharge = loan.getLoanProduct().getCharges().stream().filter(c -> penaltyChargeId.equals(c.getId())).findFirst()
                .orElse(null);
        if (penaltyCharge == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal remainingCumulativePenaltyCap = null;
        final BigDecimal maxCumulativePenaltyCap = penaltyCharge.getMaxCumulativePenaltyCap();
        if (maxCumulativePenaltyCap != null) {
            remainingCumulativePenaltyCap = maxCumulativePenaltyCap.subtract(calculateExistingPenaltyAmountForCharge(loan, penaltyCharge));
            if (remainingCumulativePenaltyCap.compareTo(BigDecimal.ZERO) <= 0) {
                return BigDecimal.ZERO;
            }
        }
        BigDecimal projectedPenaltyAmount = BigDecimal.ZERO;
        for (final OverdueLoanScheduleData overdueInstallment : overdueLoanScheduleDataList) {
            final JsonElement parsedCommand = this.fromApiJsonHelper.parse(overdueInstallment.toString());
            final JsonCommand command = JsonCommand.from(overdueInstallment.toString(), parsedCommand, this.fromApiJsonHelper, null, null,
                    null, null, null, loan.getId(), null, null, null, null, null, null, null, null);
            final BigDecimal installmentPenaltyAmount = calculateUnappliedOverduePenaltyAmountForInstallment(loan,
                    overdueInstallment.getChargeId(), overdueInstallment.getPeriodNumber(), command, remainingCumulativePenaltyCap,
                    asOfDate);
            projectedPenaltyAmount = projectedPenaltyAmount.add(installmentPenaltyAmount);
            if (remainingCumulativePenaltyCap != null) {
                remainingCumulativePenaltyCap = remainingCumulativePenaltyCap.subtract(installmentPenaltyAmount);
                if (remainingCumulativePenaltyCap.compareTo(BigDecimal.ZERO) <= 0) {
                    break;
                }
            }
        }
        return projectedPenaltyAmount;
    }

    private LoanTransaction applyChargeAdjustment(final Loan loan, final LoanCharge loanCharge, final BigDecimal transactionAmount,
            final LocalDate transactionDate, final ExternalId txnExternalId, PaymentDetail paymentDetail) {
        businessEventNotifierService.notifyPreBusinessEvent(new LoanChargeAdjustmentPreBusinessEvent(loan));

        LoanTransaction loanChargeAdjustmentTransaction = LoanTransaction.chargeAdjustment(loan, transactionAmount, transactionDate,
                txnExternalId, paymentDetail);
        LoanTransactionRelation loanTransactionRelation = LoanTransactionRelation.linkToCharge(loanChargeAdjustmentTransaction, loanCharge,
                LoanTransactionRelationTypeEnum.CHARGE_ADJUSTMENT);
        loanChargeAdjustmentTransaction.getLoanTransactionRelations().add(loanTransactionRelation);

        final LoanRepaymentScheduleTransactionProcessor loanRepaymentScheduleTransactionProcessor = loanRepaymentScheduleTransactionProcessorFactory
                .determineProcessor(loan.transactionProcessingStrategy());
        loan.addLoanTransaction(loanChargeAdjustmentTransaction);
        if (loan.isInterestBearingAndInterestRecalculationEnabled()) {
            if (loan.isProgressiveSchedule() && ((loan.hasChargeOffTransaction() && loan.hasAccelerateChargeOffStrategy())
                    || loan.hasContractTerminationTransaction())) {
                final ScheduleGeneratorDTO scheduleGeneratorDTO = loanUtilService.buildScheduleGeneratorDTO(loan, null);
                loanScheduleService.regenerateRepaymentSchedule(loan, scheduleGeneratorDTO);
            }
            reprocessLoanTransactionsService.reprocessTransactions(loan);
        } else {
            loanRepaymentScheduleTransactionProcessor.processLatestTransaction(loanChargeAdjustmentTransaction,
                    new TransactionCtx(loan.getCurrency(), loan.getRepaymentScheduleInstallments(), loan.getActiveCharges(),
                            new MoneyHolder(loan.getTotalOverpaidAsMoney()), null));
        }
        loanAccountService.saveLoanTransactionWithDataIntegrityViolationChecks(loanChargeAdjustmentTransaction);
        loanLifecycleStateMachine.determineAndTransition(loan, loan.getLastUserTransactionDate());

        loanAccountService.saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
        loanJournalEntryPoster.postJournalEntriesForLoanTransaction(loanChargeAdjustmentTransaction, false, false);
        loanAccountDomainService.setLoanDelinquencyTag(loan, transactionDate);

        return loanChargeAdjustmentTransaction;
    }

    private void undoWaivedCharge(final Map<String, Object> changes, final Loan loan, final LoanTransaction loanTransaction,
            final LoanChargePaidBy loanChargePaidBy) {
        switch (loanChargePaidBy.getLoanCharge().getChargeTimeType()) {
            case SPECIFIED_DUE_DATE -> undoSpecifiedDueDateCharge(changes, loan, loanTransaction, loanChargePaidBy);
            case INSTALMENT_FEE -> undoInstalmentFee(changes, loan, loanTransaction, loanChargePaidBy);
            default -> throw new UnsupportedOperationException(
                    "Undo waive charge is not support for this charge: " + loanChargePaidBy.getLoanCharge().getChargeTimeType());
        }
    }

    private void undoInstalmentFee(Map<String, Object> changes, Loan loan, LoanTransaction loanTransaction,
            LoanChargePaidBy loanChargePaidBy) {
        LoanCharge loanCharge = loanChargePaidBy.getLoanCharge();
        final Integer installmentNumber = loanChargePaidBy.getInstallmentNumber();
        LoanInstallmentCharge chargePerInstallment;
        // final Integer installmentNumber = command.integerValueOfParameterNamed("installmentNumber");
        if (installmentNumber != null) {
            // Get installment charge.
            chargePerInstallment = loanCharge.getInstallmentLoanCharge(installmentNumber);
            // Get installment amount waived.
            BigDecimal amountWaived = chargePerInstallment.getAmountWaived(loan.getCurrency()).getAmount();
            // Check whether the installment charge is not waived. If so throw new error
            if (!chargePerInstallment.isWaived() || amountWaived == null) {
                throw new LoanChargeWaiveCannotBeReversedException(
                        LoanChargeWaiveCannotBeReversedException.LoanChargeWaiveCannotUndoReason.NOT_WAIVED, loanCharge.getId());
            }
            loanChargeValidator.validateRepaymentTypeTransactionNotBeforeAChargeRefund(loanTransaction.getLoan(), loanTransaction,
                    "reversed");
            // Reverse waived transaction
            loanTransaction.reverse();
            // Set manually adjusted value to `1`
            loanTransaction.setManuallyAdjustedOrReversed();
            // Get loan charge outstanding amount
            BigDecimal amountOutstanding = loanCharge.getAmountOutstanding(loan.getCurrency()).getAmount();
            // Add the amount waived to outstanding amount
            loanCharge.setOutstandingAmount(amountOutstanding.add(amountWaived));
            // Get loan charge total amount waived
            BigDecimal totalAmountWaved = loanCharge.getAmountWaived(loan.getCurrency()).getAmount();
            // Subtract the amount waived from the existing amount waived.
            loanCharge.setAmountWaived(totalAmountWaved.subtract(amountWaived));
            // Get installment outstanding amount
            BigDecimal amountOutstandingPerInstallment = chargePerInstallment.getAmountOutstanding();
            // Add the amount waived to the outstanding amount of the installment
            chargePerInstallment.setOutstandingAmount(amountOutstandingPerInstallment.add(amountWaived));
            // Set the amount waived value to ZERO
            chargePerInstallment.setAmountWaived(null);
            // Reset waived flag
            chargePerInstallment.undoWaiveFlag();
            // Update installment balances
            updateRepaymentInstalmentWithWaivedAmount(loanCharge, chargePerInstallment.getInstallment(), amountWaived);
            // Update loan charge.
            loanCharge.setInstallmentLoanCharge(chargePerInstallment, chargePerInstallment.getInstallment().getInstallmentNumber());
            if (loanCharge.amount().compareTo(loanCharge.amountOutstanding()) == 0 && loanCharge.isWaived()) {
                loanCharge.undoWaived();
            }
            loan.updateLoanSummaryForUndoWaiveCharge(amountWaived, loanCharge.isPenaltyCharge());
            loanJournalEntryPoster.postJournalEntriesForLoanTransaction(loanTransaction, false, false);
            changes.put(AMOUNT, amountWaived);
        } else {
            throw new InstallmentNotFoundException(loanTransaction.getId());
        }
    }

    private void undoSpecifiedDueDateCharge(final Map<String, Object> changes, final Loan loan, final LoanTransaction loanTransaction,
            final LoanChargePaidBy loanChargePaidBy) {
        LoanCharge loanCharge = loanChargePaidBy.getLoanCharge();
        BigDecimal amountWaived = loanCharge.getAmountWaived(loan.getCurrency()).getAmount();
        if (!loanCharge.isWaived() || amountWaived == null) {
            throw new LoanChargeWaiveCannotBeReversedException(
                    LoanChargeWaiveCannotBeReversedException.LoanChargeWaiveCannotUndoReason.NOT_WAIVED, loanCharge.getId());
        }
        loanChargeValidator.validateRepaymentTypeTransactionNotBeforeAChargeRefund(loanTransaction.getLoan(), loanTransaction, "reversed");
        loanTransaction.reverse();
        loanTransaction.setManuallyAdjustedOrReversed();
        loanCharge.setOutstandingAmount(loanCharge.amountOutstanding().add(amountWaived));
        loanCharge.setAmountWaived(null);
        loanCharge.undoWaived();
        LoanRepaymentScheduleInstallment installment = loan.getRepaymentScheduleInstallments().stream()
                .filter(e -> isPartOfThisInstallment(loanCharge, e)).findFirst().orElseThrow();
        updateRepaymentInstalmentWithWaivedAmount(loanCharge, installment, amountWaived);
        loan.updateLoanSummaryForUndoWaiveCharge(amountWaived, loanCharge.isPenaltyCharge());
        loanJournalEntryPoster.postJournalEntriesForLoanTransaction(loanTransaction, false, false);
        changes.put(AMOUNT, amountWaived);
    }

    private void updateRepaymentInstalmentWithWaivedAmount(final LoanCharge loanCharge, final LoanRepaymentScheduleInstallment installment,
            final BigDecimal amountWaived) {
        if (loanCharge.isPenaltyCharge()) {
            // Get the penalty charges waived amount per installment
            BigDecimal penaltyChargesWaivedAmount = installment.getPenaltyChargesWaived(loanCharge.getLoan().getCurrency()).getAmount();
            // Subtract the amount waived from the existing fee charges waived amount.
            installment.setPenaltyChargesWaived(penaltyChargesWaivedAmount.subtract(amountWaived));
        } else {
            // Get the fee charges waived amount per installment
            BigDecimal feeChargesWaivedAmount = installment.getFeeChargesWaived(loanCharge.getLoan().getCurrency()).getAmount();
            // Subtract the amount waived from the existing fee charges waived amount.
            installment.setFeeChargesWaived(feeChargesWaivedAmount.subtract(amountWaived));
        }
    }

    private void validateAddingNewChargeAllowed(List<LoanDisbursementDetails> loanDisburseDetails) {
        boolean pendingDisbursementAvailable = false;
        for (LoanDisbursementDetails disbursementDetail : loanDisburseDetails) {
            if (disbursementDetail.actualDisbursementDate() == null) {
                pendingDisbursementAvailable = true;
                break;
            }
        }
        if (!pendingDisbursementAvailable) {
            throw new ChargeCannotBeUpdatedException("error.msg.charge.cannot.be.updated.no.pending.disbursements.in.loan",
                    "This charge cannot be added, No disbursement is pending");
        }
    }

    private void validateAddLoanCharge(final Loan loan, final Charge chargeDefinition, final LoanCharge loanCharge) {
        if (chargeDefinition.isOverdueInstallment()) {
            final String defaultUserMessage = "Installment charge cannot be added to the loan.";
            throw new LoanChargeCannotBeAddedException("loanCharge", "overdue.charge", defaultUserMessage, null,
                    chargeDefinition.getName());
        } else if (loanCharge.getDueLocalDate() != null) {
            // TODO: Review, error message seems not valid if interest recalculation is not enabled.
            boolean isCumulative = loan.getLoanRepaymentScheduleDetail().getLoanScheduleType().equals(LoanScheduleType.CUMULATIVE);
            LocalDate validationDate = loan.isInterestBearingAndInterestRecalculationEnabled() && isCumulative
                    ? loan.getLastUserTransactionDate()
                    : loan.getDisbursementDate();
            if (DateUtils.isBefore(loanCharge.getDueLocalDate(), validationDate)) {
                final String defaultUserMessage = "charge with date before last transaction date can not be added to loan.";
                throw new LoanChargeCannotBeAddedException("loanCharge", "date.is.before.last.transaction.date", defaultUserMessage, null,
                        chargeDefinition.getName());
            }
        } else if (loan.isInterestBearingAndInterestRecalculationEnabled()) {
            final List<ApiParameterError> dataValidationErrors = new ArrayList<>();
            final Set<LoanCharge> loanCharges = new HashSet<>(1);
            loanCharges.add(loanCharge);
            this.loanChargeApiJsonValidator.validateLoanCharges(loanCharges, dataValidationErrors);
            if (!dataValidationErrors.isEmpty()) {
                throw new PlatformApiDataValidationException(dataValidationErrors);
            }
        }
    }

    private boolean addCharge(final Loan loan, final Charge chargeDefinition, LoanCharge loanCharge) {
        if (!loan.hasCurrencyCodeOf(chargeDefinition.getCurrencyCode())) {
            final String errorMessage = "Charge and Loan must have the same currency.";
            throw new InvalidCurrencyException("loanCharge", "attach.to.loan", errorMessage);
        }

        if (loanCharge.getChargePaymentMode().isPaymentModeAccountTransfer()) {
            final PortfolioAccountData portfolioAccountData = this.accountAssociationsReadPlatformService
                    .retriveLoanLinkedAssociation(loan.getId());
            if (portfolioAccountData == null) {
                final String errorMessage = loanCharge.name() + "Charge  requires linked savings account for payment";
                throw new LinkedAccountRequiredException("loanCharge.add", errorMessage, loanCharge.name());
            }
        }

        loanChargeValidator.validateChargeAdditionForDisbursedLoan(loan, loanCharge);
        loanChargeValidator.validateChargeHasValidSpecifiedDateIfApplicable(loan, loanCharge, loan.getDisbursementDate());
        loanChargeService.addLoanCharge(loan, loanCharge);
        loanCharge = this.loanChargeRepository.saveAndFlush(loanCharge);

        // we want to apply charge transactions only for those loans charges that are applied when a loan is active and
        // the loan product uses Upfront Accruals, or only when the loan are closed too,
        if ((loan.getStatus().isActive() && loan.isUpfrontAccrualAccountingEnabledOnLoanProduct()) || loan.getStatus().isOverpaid()
                || loan.getStatus().isClosedObligationsMet()) {
            final LoanTransaction applyLoanChargeTransaction = loanChargeService.handleChargeAppliedTransaction(loan, loanCharge, null);
            if (applyLoanChargeTransaction != null) {
                this.loanTransactionRepository.saveAndFlush(applyLoanChargeTransaction);
                loanJournalEntryPoster.postJournalEntriesForLoanTransaction(applyLoanChargeTransaction, false, false);
                businessEventNotifierService
                        .notifyPostBusinessEvent(new LoanAccrualTransactionCreatedBusinessEvent(applyLoanChargeTransaction));
            }
        } else if (configurationDomainService.isImmediateChargeAccrualPostMaturityEnabled()
                && DateUtils.getBusinessLocalDate().isAfter(loan.getMaturityDate())) {
            final LoanTransaction loanTransaction = loanChargeService.createChargeAppliedTransaction(loan, loanCharge, null);
            this.loanTransactionRepository.saveAndFlush(loanTransaction);
            loanJournalEntryPoster.postJournalEntriesForLoanTransaction(loanTransaction, false, false);
            businessEventNotifierService.notifyPostBusinessEvent(new LoanAccrualTransactionCreatedBusinessEvent(loanTransaction));
        }

        return DateUtils.isBeforeBusinessDate(loanCharge.getDueLocalDate());
    }

    private BigDecimal calculateUnappliedOverduePenaltyAmountForInstallment(final Loan loan, final Long loanChargeId,
            final Integer periodNumber, final JsonCommand command, final BigDecimal remainingCumulativePenaltyCap,
            final LocalDate asOfDate) {
        final Charge chargeDefinition = this.chargeRepository.findOneWithNotFoundDetection(loanChargeId);
        if (remainingCumulativePenaltyCap != null && remainingCumulativePenaltyCap.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO;
        }
        final Map<Integer, LocalDate> scheduleDates = buildOverduePenaltyScheduleDates(loan, chargeDefinition, periodNumber, command,
                asOfDate);
        if (scheduleDates.isEmpty()) {
            return BigDecimal.ZERO;
        }
        BigDecimal projectedAmount = BigDecimal.ZERO;
        BigDecimal remainingCap = remainingCumulativePenaltyCap;
        for (final Map.Entry<Integer, LocalDate> entry : scheduleDates.entrySet().stream().sorted(Map.Entry.comparingByValue()).toList()) {
            final LoanCharge loanCharge = loanChargeAssembler.createNewFromJson(loan, chargeDefinition, command, entry.getValue());
            if (BigDecimal.ZERO.compareTo(loanCharge.amount()) == 0) {
                continue;
            }
            BigDecimal chargeAmount = loanCharge.amount();
            if (remainingCap != null) {
                if (remainingCap.compareTo(BigDecimal.ZERO) <= 0) {
                    break;
                }
                chargeAmount = chargeAmount.min(remainingCap);
                if (chargeAmount.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }
                remainingCap = remainingCap.subtract(chargeAmount);
            }
            projectedAmount = projectedAmount.add(chargeAmount);
        }
        return projectedAmount;
    }

    private Map<Integer, LocalDate> buildOverduePenaltyScheduleDates(final Loan loan, final Charge chargeDefinition,
            final Integer periodNumber, final JsonCommand command, final LocalDate asOfDate) {
        final Collection<Integer> frequencyNumbers = loanChargeReadPlatformService.retrieveOverdueInstallmentChargeFrequencyNumber(loan,
                chargeDefinition, periodNumber);
        final Integer feeFrequency = chargeDefinition.feeFrequency();
        final ScheduledDateGenerator scheduledDateGenerator = new DefaultScheduledDateGenerator();
        final Map<Integer, LocalDate> scheduleDates = new HashMap<>();
        final Long penaltyPostingWaitPeriodValue = this.configurationDomainService.retrieveGraceOnPenaltyPostingPeriod();
        // Penalties accrue from the day after the due date (plus posting grace). The penalty wait period is a TRIGGER
        // threshold applied in retrieveAllOverdueInstallmentsForLoan (installment becomes penalize-able only once the
        // as-of date reaches dueDate + waitPeriod); once triggered, all days from here are charged (backfilled).
        final LocalDate dueDate = command.localDateValueOfParameterNamed("dueDate");
        LocalDate startDate = dueDate.plusDays(1L + penaltyPostingWaitPeriodValue);
        int frequencyNumber = 1;
        if (feeFrequency == null) {
            // One-time penalty: only due once the (grace-adjusted) start date has been reached as of the target date.
            if (!DateUtils.isAfter(startDate, asOfDate)) {
                scheduleDates.put(frequencyNumber++, startDate);
            }
        } else {
            final int feeInterval = chargeDefinition.feeInterval() != null ? chargeDefinition.feeInterval() : 1;
            // Recurring penalty: one period per interval up to (and including) the target date.
            while (!DateUtils.isAfter(startDate, asOfDate)) {
                scheduleDates.put(frequencyNumber++, startDate);
                startDate = scheduledDateGenerator.getRepaymentPeriodDate(PeriodFrequencyType.fromInt(feeFrequency), feeInterval,
                        startDate);
            }
        }
        for (final Integer frequency : frequencyNumbers) {
            scheduleDates.remove(frequency);
        }
        final LocalDate cutoffDate = overdueChargeCutoffDateResolver.getCutoffDate(loan);
        scheduleDates.entrySet().removeIf(entry -> DateUtils.isBefore(entry.getValue(), cutoffDate));
        return scheduleDates;
    }

    private LoanOverdueDTO applyChargeToOverdueLoanInstallment(final Loan loan, final Long loanChargeId, final Integer periodNumber,
            final JsonCommand command, BigDecimal remainingCumulativePenaltyCap, final LocalDate asOfDate) {
        log.info("applyChargeToOverdueLoanInstallment: loanId={}, chargeId={}, periodNumber={}", loan.getId(), loanChargeId, periodNumber);
        boolean runInterestRecalculation = false;
        final Charge chargeDefinition = this.chargeRepository.findOneWithNotFoundDetection(loanChargeId);
        final LocalDate dueDate = command.localDateValueOfParameterNamed("dueDate");
        if (remainingCumulativePenaltyCap != null && remainingCumulativePenaltyCap.compareTo(BigDecimal.ZERO) <= 0) {
            log.info("applyChargeToOverdueLoanInstallment: loanId={}, periodNumber={}, skipping (cumulative penalty cap reached)",
                    loan.getId(), periodNumber);
            return new LoanOverdueDTO(loan, runInterestRecalculation, DateUtils.getBusinessLocalDate(), dueDate,
                    remainingCumulativePenaltyCap);
        }
        final Map<Integer, LocalDate> scheduleDates = buildOverduePenaltyScheduleDates(loan, chargeDefinition, periodNumber, command,
                asOfDate);

        LoanRepaymentScheduleInstallment installment = null;
        LocalDate lastChargeAppliedDate = dueDate;
        LocalDate recalculateFrom = DateUtils.getBusinessLocalDate();
        if (scheduleDates.isEmpty()) {
            log.info("applyChargeToOverdueLoanInstallment: loanId={}, periodNumber={}, no schedule dates to apply (cutoffDate={})",
                    loan.getId(), periodNumber, overdueChargeCutoffDateResolver.getCutoffDate(loan));
        }
        if (!scheduleDates.isEmpty()) {
            log.info("applyChargeToOverdueLoanInstallment: loanId={}, periodNumber={}, applying penalty for {} schedule date(s)",
                    loan.getId(), periodNumber, scheduleDates.size());
            installment = loan.fetchRepaymentScheduleInstallment(periodNumber);
            lastChargeAppliedDate = installment.getDueDate();
            businessEventNotifierService.notifyPreBusinessEvent(new LoanApplyOverdueChargeBusinessEvent(loan));

            List<Map.Entry<Integer, LocalDate>> sortedScheduleDates = scheduleDates.entrySet().stream().sorted(Map.Entry.comparingByValue())
                    .collect(Collectors.toList());

            for (Map.Entry<Integer, LocalDate> entry : sortedScheduleDates) {
                final LoanCharge loanCharge = loanChargeAssembler.createNewFromJson(loan, chargeDefinition, command, entry.getValue());

                if (BigDecimal.ZERO.compareTo(loanCharge.amount()) == 0) {
                    continue;
                }

                if (remainingCumulativePenaltyCap != null) {
                    if (remainingCumulativePenaltyCap.compareTo(BigDecimal.ZERO) <= 0) {
                        break;
                    }
                    BigDecimal cappedAmount = loanCharge.amount().min(remainingCumulativePenaltyCap);
                    if (cappedAmount.compareTo(BigDecimal.ZERO) <= 0) {
                        continue;
                    }
                    if (cappedAmount.compareTo(loanCharge.amount()) < 0) {
                        loanCharge.setAmount(cappedAmount);
                        loanCharge.setAmountOutstanding(loanCharge.calculateOutstanding());
                    }
                    remainingCumulativePenaltyCap = remainingCumulativePenaltyCap.subtract(loanCharge.amount());
                }

                LoanOverdueInstallmentCharge overdueInstallmentCharge = new LoanOverdueInstallmentCharge(loanCharge, installment,
                        entry.getKey());
                loanCharge.updateOverdueInstallmentCharge(overdueInstallmentCharge);

                boolean isAppliedOnBackDate = addCharge(loan, chargeDefinition, loanCharge);
                runInterestRecalculation = runInterestRecalculation || isAppliedOnBackDate;
                if (DateUtils.isBefore(entry.getValue(), recalculateFrom)) {
                    recalculateFrom = entry.getValue();
                }
                if (DateUtils.isAfter(entry.getValue(), lastChargeAppliedDate)) {
                    lastChargeAppliedDate = entry.getValue();
                }
            }
            businessEventNotifierService.notifyPostBusinessEvent(new LoanApplyOverdueChargeBusinessEvent(loan));
            businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));
            log.info("applyChargeToOverdueLoanInstallment: loanId={}, periodNumber={}, completed, runInterestRecalculation={}",
                    loan.getId(), periodNumber, runInterestRecalculation);
        }

        return new LoanOverdueDTO(loan, runInterestRecalculation, recalculateFrom, lastChargeAppliedDate, remainingCumulativePenaltyCap);
    }

    private BigDecimal calculateExistingPenaltyAmountForCharge(Loan loan, Charge chargeDefinition) {
        BigDecimal amount = loan.getCharges().stream().filter(LoanCharge::isPenaltyCharge).filter(LoanCharge::isActive)
                .filter(c -> c.getCharge().getId().equals(chargeDefinition.getId())).map(LoanCharge::amount)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        log.info("calculateExistingPenaltyAmountForCharge: loanId={}, chargeId={}, existingPenaltyAmount={}", loan.getId(),
                chargeDefinition.getId(), amount);
        return amount;
    }

    private void addInstallmentIfPenaltyAppliedAfterLastDueDate(Loan loan, LocalDate lastChargeDate) {
        if (lastChargeDate == null) {
            return;
        }
        List<LoanRepaymentScheduleInstallment> installments = loan.getRepaymentScheduleInstallments();
        if (installments.isEmpty()) {
            return;
        }
        // Find the last non-recalculated, non-downpayment installment
        LoanRepaymentScheduleInstallment lastInstallment = null;
        for (int i = installments.size() - 1; i >= 0; i--) {
            LoanRepaymentScheduleInstallment inst = installments.get(i);
            if (!inst.isRecalculatedInterestComponent()) {
                lastInstallment = inst;
                break;
            }
        }
        if (lastInstallment == null || lastInstallment.getDueDate() == null) {
            return;
        }
        if (DateUtils.isAfter(lastChargeDate, lastInstallment.getDueDate())) {
            if (lastInstallment.isAdditional()) {
                log.info(
                        "addInstallmentIfPenaltyAppliedAfterLastDueDate: loanId={}, extending additional installment dueDate from {} to {}",
                        loan.getId(), lastInstallment.getDueDate(), lastChargeDate);
                lastInstallment.updateDueDate(lastChargeDate);
                // Remove any trailing recalculated installments that were created before this fix.
                // The extended additional installment now covers the full post-maturity period, making
                // the recalculated tails redundant. Charges will be redistributed during reprocessTransactions.
                while (!installments.isEmpty() && installments.get(installments.size() - 1).isRecalculatedInterestComponent()) {
                    installments.remove(installments.size() - 1);
                }
                return;
            }

            log.info(
                    "addInstallmentIfPenaltyAppliedAfterLastDueDate: loanId={}, adding additional installment (lastChargeDate={}, lastDueDate={})",
                    loan.getId(), lastChargeDate, lastInstallment.getDueDate());
            // Remove trailing recalculated installments before adding the new one
            while (!installments.isEmpty() && installments.get(installments.size() - 1).isRecalculatedInterestComponent()) {
                installments.remove(installments.size() - 1);
            }
            if (installments.isEmpty()) {
                return;
            }
            lastInstallment = installments.get(installments.size() - 1);
            if (lastInstallment.getDueDate() == null) {
                return;
            }
            // Create an additional installment as the single post-maturity bucket for penalty amounts.
            // Actual amounts are populated during the subsequent reprocessTransactions call.
            LoanRepaymentScheduleInstallment newEntry = new LoanRepaymentScheduleInstallment(loan, installments.size() + 1,
                    lastInstallment.getDueDate(), lastChargeDate, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false,
                    null);
            newEntry.markAsAdditional();
            loan.addLoanRepaymentScheduleInstallment(newEntry);
        }
    }

    public Loan runScheduleRecalculation(Loan loan, final LocalDate recalculateFrom) {
        log.info("runScheduleRecalculation: loanId={}, recalculateFrom={}, interestRecalcEnabled={}, chargedOff={}", loan.getId(),
                recalculateFrom, loan.isInterestBearingAndInterestRecalculationEnabled(), loan.isChargedOff());
        if (loan.isInterestBearingAndInterestRecalculationEnabled() && !loan.isChargedOff()) {
            ScheduleGeneratorDTO generatorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);
            loanScheduleService.handleRegenerateRepaymentScheduleWithInterestRecalculation(loan, generatorDTO);
            loanAccrualsProcessingService.reprocessExistingAccruals(loan, true);
            loanAccrualsProcessingService.processIncomePostingAndAccruals(loan, true);
            loan = loanAccountService.saveAndFlushLoanWithDataIntegrityViolationChecks(loan);
            log.info("runScheduleRecalculation: loanId={}, completed successfully", loan.getId());
        } else {
            log.info("runScheduleRecalculation: loanId={}, skipped (conditions not met)", loan.getId());
        }
        return loan;
    }

    private JsonCommand adaptLoanChargeRefundCommandForFurtherRepaymentProcessing(JsonCommand command, BigDecimal fullRefundAbleAmount) {
        // creates JsonCommand for onward repayment processing
        JsonObject jsonObject = (JsonObject) this.fromApiJsonHelper.parse(command.json());

        String dateFormat;
        if (this.fromApiJsonHelper.parameterExists("dateFormat", jsonObject)) {
            dateFormat = this.fromApiJsonHelper.extractStringNamed("dateFormat", jsonObject);
        } else {
            dateFormat = "dd MMMM yyyy";
            jsonObject.addProperty("dateFormat", dateFormat);
        }
        DateTimeFormatter dateTimeFormatter = DateTimeFormatter.ofPattern(dateFormat);
        LocalDate transactionDate = DateUtils.getBusinessLocalDate();
        String transactionDateString = transactionDate.format(dateTimeFormatter);
        jsonObject.addProperty("transactionDate", transactionDateString);
        if (!this.fromApiJsonHelper.parameterExists("transactionAmount", jsonObject)) {
            jsonObject.addProperty("transactionAmount", fullRefundAbleAmount.toString());
        }
        jsonObject.remove("loanChargeId");
        jsonObject.remove("installmentNumber");
        jsonObject.remove("dueDate");

        return JsonCommand.fromExistingCommand(command, jsonObject);
    }

    private BigDecimal loanChargeValidateRefundAmount(LoanCharge loanCharge, LoanInstallmentCharge installmentChargeEntry,
            BigDecimal transactionAmount) {
        // if transactionAmount not provided return max refundable amount (amount paid minus previous refunds)
        BigDecimal chargeAmountPaid;
        BigDecimal chargeAmountRefunded = BigDecimal.ZERO;
        MonetaryCurrency loanCurrency = loanCharge.getLoan().getCurrency();
        if (loanCharge.isInstalmentFee() && installmentChargeEntry != null) {
            final Integer installmentNumber = installmentChargeEntry.getRepaymentInstallment().getInstallmentNumber();
            chargeAmountPaid = installmentChargeEntry.getAmountPaid(loanCurrency).getAmount();
            for (LoanChargePaidBy loanChargePaidBy : loanCharge.getLoanChargePaidBySet()) {
                if (installmentNumber.equals(loanChargePaidBy.getInstallmentNumber()) && isRefundElementOfChargeRefund(loanChargePaidBy)) {
                    chargeAmountRefunded = chargeAmountRefunded.add(loanChargePaidBy.getAmount());
                }
            }
        } else {
            chargeAmountPaid = loanCharge.getAmountPaid(loanCurrency).getAmount();
            for (LoanChargePaidBy loanChargePaidBy : loanCharge.getLoanChargePaidBySet()) {
                if (isRefundElementOfChargeRefund(loanChargePaidBy)) {
                    chargeAmountRefunded = chargeAmountRefunded.add(loanChargePaidBy.getAmount());
                }
            }
        }
        chargeAmountRefunded = chargeAmountRefunded.multiply(BigDecimal.valueOf(-1));

        if (chargeAmountRefunded.compareTo(chargeAmountPaid) > 0) {
            final String errorMessage = "loan.charge.more.refunded.than.paid.unexpected.system.error";
            final String details = "Paid: " + chargeAmountPaid.toString() + "  Refunded: " + chargeAmountPaid;
            throw new LoanChargeRefundException(errorMessage, details);
        }

        BigDecimal refundableAmount = chargeAmountPaid.subtract(chargeAmountRefunded);
        // refund amount was provided.
        if (transactionAmount != null && transactionAmount.compareTo(refundableAmount) > 0) {
            final String errorMessage = "loan.charge.transaction.amount.is.more.than.is.refundable";
            final String details = "transactionAmount: " + transactionAmount + "  Refundable: " + refundableAmount;
            throw new LoanChargeRefundException(errorMessage, details);
        }

        return refundableAmount;
    }

    private LoanCharge retrieveLoanChargeBy(final Long loanId, final Long loanChargeId) {
        final LoanCharge loanCharge = this.loanChargeRepository.findById(loanChargeId)
                .orElseThrow(() -> new LoanChargeNotFoundException(loanChargeId));

        if (loanCharge.hasNotLoanIdentifiedBy(loanId)) {
            throw new LoanChargeNotFoundException(loanChargeId, loanId);
        }
        return loanCharge;
    }

    private boolean isRefundElementOfChargeRefund(LoanChargePaidBy loanChargePaidBy) {
        // The Refund Element is always negative
        return (loanChargePaidBy.getLoanTransaction().isChargeRefund() && loanChargePaidBy.getAmount().compareTo(BigDecimal.ZERO) < 0);
    }

    private LoanInstallmentCharge loanChargeRefundEntranceValidation(LoanCharge loanCharge, Integer installmentNumber, LocalDate dueDate) {

        LoanInstallmentCharge installmentChargeEntry = null;

        Loan loan = loanCharge.getLoan();
        if (!(loan.isOpen() || loan.getStatus().isClosedObligationsMet() || loan.getStatus().isOverpaid())) {
            final String errorMessage = "loan.charge.refund.invalid.status";
            throw new LoanChargeRefundException(errorMessage, loan.getStatus().toString());
        }

        if (dueDate != null && installmentNumber != null) {
            throwLoanChargeRefundException("loan.charge.refund.dueDate.and.installmentNumber.provided.use.only.one", installmentNumber,
                    dueDate);
        }

        if (loanCharge.isInstalmentFee()) { // identify specific installment
            if (dueDate == null && installmentNumber == null) {
                throwLoanChargeRefundException(
                        "loan.charge.refund.neither.dueDate.nor.installmentNumber.provided.for.this.installment.charge", installmentNumber,
                        dueDate);
            }

            if (dueDate != null) {
                installmentChargeEntry = loanCharge.getInstallmentLoanCharge(dueDate);
            } else if (installmentNumber != null) {
                installmentChargeEntry = loanCharge.getInstallmentLoanCharge(installmentNumber);
            }

            if (installmentChargeEntry == null) {
                throwLoanChargeRefundException("loan.charge.refund.installment.not.found", installmentNumber, dueDate);
            }
        } else {

            if (dueDate != null || installmentNumber != null) {
                throwLoanChargeRefundException(
                        "loan.charge.refund.dueDate.or.installmentNumber.provided.but.this.is.not.an.installment.charge", installmentNumber,
                        dueDate);
            }
        }

        return installmentChargeEntry;
    }

    private void loanChargeAdjustmentEntranceValidation(final LoanCharge loanCharge, final BigDecimal transactionAmount) {
        final Loan loan = loanCharge.getLoan();
        if (!(loan.isOpen() || loan.getStatus().isClosedObligationsMet() || loan.getStatus().isOverpaid())) {
            final String errorCode = "loan.charge.adjustment.invalid.status";
            throw new LoanChargeAdjustmentException(errorCode,
                    "Adjustment is not supported for the status of " + loan.getStatus().toString());
        }

        if (transactionAmount.compareTo(loanCharge.amount()) > 0) {
            final String errorCode = "loan.charge.adjustment.invalid.amount";
            throw new LoanChargeAdjustmentException(errorCode,
                    "Transaction amount cannot be higher than the charge amount: " + loanCharge.amount());
        }

        BigDecimal availableAmountForAdjustment = calculateAvailableAmountForChargeAdjustment(loanCharge);
        if (transactionAmount.compareTo(availableAmountForAdjustment) > 0) {
            final String errorCode = "loan.charge.adjustment.invalid.amount";
            throw new LoanChargeAdjustmentException(errorCode,
                    "Transaction amount cannot be higher than the available charge amount for adjustment: " + availableAmountForAdjustment);
        }
        checkClientOrGroupActive(loan);
        loanDownPaymentTransactionValidator.validateAccountStatus(loan, LoanEvent.LOAN_CHARGE_ADJUSTMENT);
    }

    private BigDecimal calculateAvailableAmountForChargeAdjustment(final LoanCharge loanCharge) {
        BigDecimal availableAmountForAdjustment = loanCharge.amount();
        for (LoanTransaction loanTransaction : loanCharge.getLoan().getLoanTransactions()) {
            if (loanTransaction.isNotReversed() && loanTransaction.getTypeOf().isChargeAdjustment()) {
                LoanTransactionRelation loanTransactionRelation = loanTransaction.getLoanTransactionRelations().stream()
                        .filter(e -> e.getToCharge() != null).findFirst().orElseThrow();
                if (loanCharge.equals(loanTransactionRelation.getToCharge())) {
                    availableAmountForAdjustment = availableAmountForAdjustment.subtract(loanTransaction.getAmount());
                }
            }
        }
        return availableAmountForAdjustment;
    }

    private void throwLoanChargeRefundException(String errorMessage, Integer installmentNumber, LocalDate dueDate) {
        String dueDateValue = "";
        String installmentNumberValue = "";
        if (dueDate != null) {
            dueDateValue = dueDate.toString();
        }
        if (installmentNumber != null) {
            installmentNumberValue = installmentNumber.toString();
        }
        throw new LoanChargeRefundException(errorMessage, "dueDate: " + dueDateValue + "  installmentNumber: " + installmentNumberValue);
    }

    private void checkClientOrGroupActive(final Loan loan) {
        final Client client = loan.client();
        if (client != null) {
            if (client.isNotActive()) {
                throw new ClientNotActiveException(client.getId());
            }
        }
        final Group group = loan.group();
        if (group != null) {
            if (group.isNotActive()) {
                throw new GroupNotActiveException(group.getId());
            }
        }
    }

    public LoanTransaction waiveLoanCharge(final Loan loan, final LoanCharge loanCharge, final Map<String, Object> changes,
            final Integer loanInstallmentNumber, final ScheduleGeneratorDTO scheduleGeneratorDTO, final Money accruedCharge,
            final ExternalId externalId, final LocalDate transactionDate) {
        final Money amountWaived = loanCharge.waive(loan.getCurrency(), loanInstallmentNumber);
        changes.put("amount", amountWaived.getAmount());

        Money unrecognizedIncome = amountWaived.zero();
        Money chargeComponent = amountWaived;
        if (loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            Money receivableCharge;
            if (loanInstallmentNumber != null) {
                receivableCharge = accruedCharge
                        .minus(loanCharge.getInstallmentLoanCharge(loanInstallmentNumber).getAmountPaid(loan.getCurrency()));
            } else {
                receivableCharge = accruedCharge.minus(loanCharge.getAmountPaid(loan.getCurrency()));
            }
            if (receivableCharge.isLessThanZero()) {
                receivableCharge = amountWaived.zero();
            }
            if (amountWaived.isGreaterThan(receivableCharge)) {
                chargeComponent = receivableCharge;
                unrecognizedIncome = amountWaived.minus(receivableCharge);
            }
        }
        Money feeChargesWaived = chargeComponent;
        Money penaltyChargesWaived = Money.zero(loan.getCurrency());
        if (loanCharge.isPenaltyCharge()) {
            penaltyChargesWaived = chargeComponent;
            feeChargesWaived = Money.zero(loan.getCurrency());
        }

        final LocalDate businessDate = DateUtils.getBusinessLocalDate();

        scheduleGeneratorDTO.setRecalculateFrom(transactionDate);

        loan.updateSummaryWithTotalFeeChargesDueAtDisbursement(loan.deriveSumTotalOfChargesDueAtDisbursement());

        final LoanTransaction waiveLoanChargeTransaction = LoanTransaction.waiveLoanCharge(loan, loan.getOffice(), amountWaived,
                transactionDate, feeChargesWaived, penaltyChargesWaived, unrecognizedIncome, externalId);
        final LoanChargePaidBy loanChargePaidBy = new LoanChargePaidBy(waiveLoanChargeTransaction, loanCharge,
                waiveLoanChargeTransaction.getAmount(loan.getCurrency()).getAmount(), loanInstallmentNumber,
                configurationDomainService.getTaxRoundingMode());
        waiveLoanChargeTransaction.getLoanChargesPaid().add(loanChargePaidBy);
        loan.addLoanTransaction(waiveLoanChargeTransaction);
        if (loan.isCumulativeSchedule() && loan.isInterestBearingAndInterestRecalculationEnabled()
                && DateUtils.isBefore(loanCharge.getDueLocalDate(), businessDate)) {
            loanScheduleService.regenerateRepaymentScheduleWithInterestRecalculation(loan, scheduleGeneratorDTO);
        } else if (loan.isProgressiveSchedule() && ((loan.hasChargeOffTransaction() && loan.hasAccelerateChargeOffStrategy())
                || loan.hasContractTerminationTransaction())) {
            loanScheduleService.regenerateRepaymentSchedule(loan, scheduleGeneratorDTO);
        }
        // Waive of charges whose due date falls after latest 'repayment' transaction don't require entire loan schedule
        // to be reprocessed.
        if (!loanCharge.isDueAtDisbursement() && loanCharge.isPaidOrPartiallyPaid(loan.getCurrency())) {
            reprocessLoanTransactionsService.reprocessTransactions(loan);
        } else {
            // reprocess loan schedule based on charge been waived.
            final LoanRepaymentScheduleProcessingWrapper wrapper = new LoanRepaymentScheduleProcessingWrapper();
            wrapper.reprocess(loan.getCurrency(), loan.getDisbursementDate(), loan.getRepaymentScheduleInstallments(),
                    loan.getActiveCharges());
        }

        loanLifecycleStateMachine.determineAndTransition(loan, waiveLoanChargeTransaction.getTransactionDate());

        return waiveLoanChargeTransaction;
    }

    @Override
    @Transactional
    public CommandProcessingResult payByChargeId(Long loanId, Long chargeId, JsonCommand command) {
        this.loanChargeApiJsonValidator.validateChargeDefinitionPaymentTransaction(command.json());
        Loan loan = this.loanAssembler.assembleFrom(loanId);
        checkClientOrGroupActive(loan);

        // Validate loan is active
        if (!loan.getStatus().isActive()) {
            throw new LoanChargeCannotBePayedException(LoanChargeCannotBePayedException.LoanChargeCannotBePayedReason.LOAN_INACTIVE,
                    loanId);
        }

        // Reconcile overdue penalties to the transaction date BEFORE resolving/allocating the charge, so a penalty the
        // charge-payment template projects (but COB has not yet applied) becomes a real, payable charge and the
        // allocations built below reflect it. The reconcile runs in this pre-event (gated on the feature config by its
        // listener); makeMultiChargePayment no longer fires it, since allocations are built here, after the reconcile.
        final LocalDate transactionDate = command.localDateValueOfParameterNamed("transactionDate");
        businessEventNotifierService.notifyPreBusinessEvent(new LoanChargePaymentPreBusinessEvent(loan, transactionDate));
        loan = this.loanAssembler.assembleFrom(loanId);

        List<LoanCharge> matchingCharges = loan.getActiveCharges().stream()
                .filter(lc -> lc.getCharge() != null && lc.getCharge().getId().equals(chargeId) && !lc.isPaid() && !lc.isWaived())
                .sorted(LoanChargeEffectiveDueDateComparator.INSTANCE).collect(Collectors.toList());
        // A charge that is genuinely not on this loan is still a bad request. But a charge that merely has nothing left
        // to pay (already fully paid/waived) must NOT block the money: with no allocation the whole amount falls
        // through
        // to the repayment booked at the end of this method.
        if (matchingCharges.isEmpty()
                && loan.getActiveCharges().stream().noneMatch(lc -> lc.getCharge() != null && lc.getCharge().getId().equals(chargeId))) {
            throw new LoanChargeNotFoundException(chargeId, loanId);
        }

        // Get transaction amount (transactionDate already extracted above, before the reconcile pre-event)
        BigDecimal remainingAmount = command.bigDecimalValueOfParameterNamed("transactionAmount");

        // Validate transaction amount is provided and positive
        if (remainingAmount == null || remainingAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.charge.payment.amount.invalid",
                    "Transaction amount must be provided and greater than zero", remainingAmount);
        }
        final ExternalId requestExternalId = externalIdFactory.createFromCommand(command, LoanApiConstants.externalIdParameterName);
        final Map<String, Object> changes = new LinkedHashMap<>();
        final PaymentDetail paymentDetail = paymentDetailWritePlatformService.createAndPersistPaymentDetail(command, changes);
        final String noteText = command.stringValueOfParameterNamedAllowingNull("note");

        // The payment is intentionally NOT capped at the charge outstanding. Whatever fits the targeted charge(s) is
        // allocated below and booked as a charge payment; any surplus is booked as a repayment so incoming money is
        // never blocked.
        final List<Long> paidChargeIds = new ArrayList<>();
        final List<LoanChargePaidByData> allocations = new ArrayList<>();
        BigDecimal totalAmountToPay = BigDecimal.ZERO;

        // Process each charge using the same logic as payLoanCharge (reuse business logic)
        // Create transactions in memory first, then batch process - optimized for DB calls
        for (LoanCharge loanCharge : matchingCharges) {
            if (remainingAmount.compareTo(BigDecimal.ZERO) <= 0) {
                break; // No more amount to pay
            }

            BigDecimal chargeOutstanding;
            Integer installmentNumber = null;
            // Handle installment fees - reuse logic from payLoanCharge
            if (loanCharge.isInstalmentFee()) {
                LoanInstallmentCharge chargePerInstallment = loanCharge.getUnpaidInstallmentLoanCharge();
                if (chargePerInstallment == null) {
                    continue; // Skip fully paid installment charges
                }
                // Validate repayment installment exists (defensive check)
                if (chargePerInstallment.getRepaymentInstallment() == null) {
                    throw new GeneralPlatformDomainRuleException("error.msg.loan.charge.installment.missing",
                            "Repayment installment is missing for installment charge " + loanCharge.getId(), loanCharge.getId());
                }
                installmentNumber = chargePerInstallment.getRepaymentInstallment().getInstallmentNumber();
                chargeOutstanding = chargePerInstallment.getAmountOutstanding();
            } else {
                chargeOutstanding = loanCharge.getAmountOutstanding(loan.getCurrency()).getAmount();
            }

            BigDecimal amountToPay = remainingAmount.min(chargeOutstanding);
            allocations.add(new LoanChargePaidByData(null, amountToPay, installmentNumber, loanCharge.getId(), null));
            remainingAmount = remainingAmount.subtract(amountToPay);
            totalAmountToPay = totalAmountToPay.add(amountToPay);
            paidChargeIds.add(loanCharge.getId());
        }
        // Book the charge payment first for the amount that fits the targeted charge(s). Creating it before the
        // repayment keeps its id lower, so LoanTransactionComparator (which, for two same-date transactions, falls
        // through to created-date then id) always orders it ahead of the repayment during reprocessing / interest
        // recalculation - the targeted charge is settled before the surplus cascades.
        LoanTransaction chargePaymentTransaction = null;
        if (!allocations.isEmpty()) {
            chargePaymentTransaction = this.loanAccountDomainService.makeMultiChargePayment(loan, allocations, transactionDate,
                    totalAmountToPay, paymentDetail, noteText, requestExternalId, false);
            this.loanAccountDomainService.setLoanDelinquencyTag(loan, DateUtils.getBusinessLocalDate());
        }

        // Never block incoming money: any amount beyond the targeted charge's outstanding (rounding or intentional
        // extra) is booked as a regular repayment. It cascades penalty->fee->interest->principal per the product's
        // strategy and parks any true surplus as an overpayment. The same PaymentDetail is reused because this is one
        // physical payment (one receipt) - a separate detail would double-count the receipt in cash reconciliation. The
        // repayment's external id is derived from the caller's (gateway) external id with an "_E" suffix so the excess
        // leg is recognisable during reconciliation (see buildExcessRepaymentExternalId); both transaction ids are
        // returned for traceability.
        final BigDecimal repaymentAmount = remainingAmount;
        LoanTransaction repaymentTransaction = null;
        if (repaymentAmount.compareTo(BigDecimal.ZERO) > 0) {
            final ExternalId repaymentExternalId = buildExcessRepaymentExternalId(requestExternalId);
            repaymentTransaction = this.loanAccountDomainService.makeRepayment(LoanTransactionType.REPAYMENT, loan, transactionDate,
                    repaymentAmount, paymentDetail, noteText, repaymentExternalId, false, null, false, null, false);
            loan = repaymentTransaction.getLoan();
        }

        changes.put("totalPaidAmount", totalAmountToPay);
        changes.put("chargeDefinitionId", chargeId);
        changes.put("paidChargeIds", paidChargeIds);
        if (repaymentTransaction != null) {
            changes.put("repaymentAmount", repaymentAmount);
            changes.put("repaymentTransactionId", repaymentTransaction.getId());
        }

        final Long primaryTransactionId = chargePaymentTransaction != null ? chargePaymentTransaction.getId()
                : (repaymentTransaction != null ? repaymentTransaction.getId() : null);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(chargeId)
                .withOfficeId(loan.getOfficeId()).withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId)
                .with(changes).withSubEntityId(primaryTransactionId).build();
    }

    /**
     * Builds the external id for the excess-settlement repayment leg of a charge payment. When the caller supplies a
     * (gateway) external id, the repayment reuses it with an "_E" suffix so it is recognisable as the excess leg of the
     * same settlement during reconciliation. Falls back to the default external id (auto-generated when enabled, else
     * empty) when no external id was supplied, or when the suffixed value would exceed the {@code external_id} column
     * length ({@code m_loan_transaction.external_id} is {@code VARCHAR(100)}).
     */
    private ExternalId buildExcessRepaymentExternalId(final ExternalId requestExternalId) {
        final int externalIdMaxLength = 100;
        final String excessSuffix = "_E";
        if (requestExternalId != null && !requestExternalId.isEmpty()) {
            final String candidate = requestExternalId.getValue() + excessSuffix;
            if (candidate.length() <= externalIdMaxLength) {
                return new ExternalId(candidate);
            }
        }
        return externalIdFactory.create();
    }

    @Override
    @Transactional
    public CommandProcessingResult waiveBulkLoanCharges(Long loanId, JsonCommand command) {
        // Validate loan status - single DB call with charges loaded
        final Loan loan = this.loanAssembler.assembleFrom(loanId);
        if (!loan.getStatus().isActive() || loan.isClosed()) {
            throw new LoanChargeCannotBeWaivedException(LoanChargeCannotBeWaivedException.LoanChargeCannotBeWaivedReason.LOAN_INACTIVE,
                    loan.getId());
        }
        checkClientOrGroupActive(loan);

        // Resolve transaction date from request or default to today's business date
        LocalDate transactionDate = command.localDateValueOfParameterNamed(LoanApiConstants.transactionDateParamName);
        if (transactionDate == null) {
            transactionDate = DateUtils.getLocalDateOfTenant();
        }

        // Extract charge IDs
        final Long[] chargeIdsForWaiver = command.longArrayValueOfParameterNamed("chargeIds");
        if (chargeIdsForWaiver == null || chargeIdsForWaiver.length == 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.charges.empty", "No charges provided for waiver", loanId);
        }

        // Validate no null values in charge IDs array
        for (int i = 0; i < chargeIdsForWaiver.length; i++) {
            if (chargeIdsForWaiver[i] == null) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.charge.id.null", "Charge ID at index " + i + " is null",
                        loanId);
            }
        }

        // Pre-validate all charges before processing (using already-loaded charges from loan)
        final Set<Long> chargeIdSet = Set.of(chargeIdsForWaiver);
        final List<LoanCharge> chargesToWaive = new ArrayList<>();
        for (LoanCharge loanCharge : loan.getCharges()) {
            if (chargeIdSet.contains(loanCharge.getId())) {
                if (!loanCharge.isActive()) {
                    throw new LoanChargeCannotBeWaivedException(
                            LoanChargeCannotBeWaivedException.LoanChargeCannotBeWaivedReason.LOAN_INACTIVE, loanCharge.getId());
                } else if (loanCharge.isWaived()) {
                    throw new LoanChargeCannotBeWaivedException(
                            LoanChargeCannotBeWaivedException.LoanChargeCannotBeWaivedReason.ALREADY_WAIVED, loanCharge.getId());
                } else if (loanCharge.isPaid()) {
                    throw new LoanChargeCannotBeWaivedException(
                            LoanChargeCannotBeWaivedException.LoanChargeCannotBeWaivedReason.ALREADY_PAID, loanCharge.getId());
                }
                chargesToWaive.add(loanCharge);
            }
        }

        if (chargesToWaive.isEmpty()) {
            throw new GeneralPlatformDomainRuleException("error.msg.loan.charges.empty", "No valid charges found for waiver", loanId);
        }

        // Batch process all waivers
        final Map<String, Object> changes = new LinkedHashMap<>();

        // Determine earliest recalculate date (for optimized schedule regeneration)
        LocalDate recalculateFrom = null;
        for (LoanCharge charge : chargesToWaive) {
            if (charge.getDueLocalDate() != null) {
                if (recalculateFrom == null || DateUtils.isBefore(charge.getDueLocalDate(), recalculateFrom)) {
                    recalculateFrom = charge.getDueLocalDate();
                }
            }
        }

        final ScheduleGeneratorDTO scheduleGeneratorDTO = this.loanUtilService.buildScheduleGeneratorDTO(loan, recalculateFrom);

        // Process each waiver using the same logic as waiveLoanCharge (reuse business
        // logic)
        final List<LoanTransaction> waiveTransactions = new ArrayList<>();
        Money totalWaivedAmount = Money.zero(loan.getCurrency());

        // Validate that bulk waive is not used for installment fees
        for (LoanCharge loanCharge : chargesToWaive) {
            if (loanCharge.isInstalmentFee()) {
                throw new GeneralPlatformDomainRuleException("error.msg.loan.charge.bulk.waive.not.supported.for.installment.fee",
                        "Bulk waive is not supported for installment fee charges. Please waive installment charges individually.",
                        loanCharge.getId());
            }
        }

        // Calculate accrued charges for all charges to be waived (in a single pass to
        // optimize DB queries)
        Map<Long, Money> accruedChargeMap = new HashMap<>();
        for (LoanCharge loanCharge : chargesToWaive) {
            Money accruedCharge = Money.zero(loan.getCurrency());
            if (loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
                Integer installmentNumber = null;
                // Remove installment fee logic since we validated above it's not allowed
                Collection<LoanChargePaidByData> chargePaidByCollection = this.loanChargeReadPlatformService
                        .retrieveLoanChargesPaidBy(loanCharge.getId(), LoanTransactionType.ACCRUAL, installmentNumber);
                for (LoanChargePaidByData chargePaidByData : chargePaidByCollection) {
                    accruedCharge = accruedCharge.plus(chargePaidByData.getAmount());
                }
                accruedChargeMap.put(loanCharge.getId(), accruedCharge);
            }
        }

        // Process each waiver - create transactions in memory first
        for (LoanCharge loanCharge : chargesToWaive) {
            // Notify pre-event
            businessEventNotifierService.notifyPreBusinessEvent(new LoanWaiveChargeBusinessEvent(loanCharge));

            // Get installment number if applicable (same logic as waiveLoanCharge)
            Integer loanInstallmentNumber = null;

            // Get accrued charge from pre-calculated map
            Money accruedCharge = accruedChargeMap.getOrDefault(loanCharge.getId(), Money.zero(loan.getCurrency()));

            // Waive the charge using the same method as single charge waiver (reuse business logic)
            final ExternalId externalId = externalIdFactory.create();
            final LoanTransaction waiveTransaction = waiveLoanCharge(loan, loanCharge, changes, loanInstallmentNumber, scheduleGeneratorDTO,
                    accruedCharge, externalId, transactionDate);

            waiveTransactions.add(waiveTransaction);
            totalWaivedAmount = totalWaivedAmount.plus(waiveTransaction.getAmount(loan.getCurrency()));

            // Notify post-event
            businessEventNotifierService.notifyPostBusinessEvent(new LoanWaiveChargeBusinessEvent(loanCharge));
        }

        // Batch save all transactions at ONCE (single DB call)
        if (!waiveTransactions.isEmpty()) {
            this.loanTransactionRepository.saveAll(waiveTransactions);
            this.loanTransactionRepository.flush();

            // Save loan ONCE (single DB call)
            this.loanRepositoryWrapper.saveAndFlush(loan);

            // Post journal entries per transaction (reuse same logic as waiveLoanCharge)
            // This ensures proper accounting entries for each transaction
            for (LoanTransaction transaction : waiveTransactions) {
                this.loanJournalEntryPoster.postJournalEntriesForLoanTransaction(transaction, false, false);
            }

            // For NPA loans with periodic accrual accounting, create ACCRUAL_WRITEOFF transactions for waived charges
            // Note: createAccrualWriteoffForWaivedCharges already checks NPA and periodic accrual accounting
            for (LoanTransaction waiveTransaction : waiveTransactions) {
                createAccrualWriteoffForWaivedCharges(loan, waiveTransaction);
            }

            // Handle interest recalculation if needed (ONCE after all waivers)
            if (loan.isInterestBearingAndInterestRecalculationEnabled() && recalculateFrom != null
                    && DateUtils.isBefore(recalculateFrom, DateUtils.getBusinessLocalDate())) {
                loanAccrualsProcessingService.reprocessExistingAccruals(loan, true);
                loanAccrualsProcessingService.processIncomePostingAndAccruals(loan, true);
            }

            // Update delinquency tag ONCE (single DB call)
            this.loanAccountDomainService.setLoanDelinquencyTag(loan, DateUtils.getBusinessLocalDate());
        }

        // Notify balance changed event ONCE
        businessEventNotifierService.notifyPostBusinessEvent(new LoanBalanceChangedBusinessEvent(loan));

        // Build result with waived charges info
        changes.put("totalWaivedAmount", totalWaivedAmount.getAmount());
        changes.put("chargesWaived", chargesToWaive.size());
        changes.put("chargeIds", chargeIdsForWaiver);

        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withOfficeId(loan.getOfficeId())
                .withClientId(loan.getClientId()).withGroupId(loan.getGroupId()).withLoanId(loanId).with(changes).build();
    }

    /**
     * Creates ACCRUAL_WRITEOFF transaction for waived charges on NPA loans with periodic accrual accounting.
     */
    private void createAccrualWriteoffForWaivedCharges(final Loan loan, final LoanTransaction waiveTransaction) {
        if (!loan.isNpa() || !loan.isPeriodicAccrualAccountingEnabledOnLoanProduct()) {
            return;
        }

        BigDecimal waivedFee = MathUtil.nullToZero(waiveTransaction.getFeeChargesPortion());
        BigDecimal waivedPenalty = MathUtil.nullToZero(waiveTransaction.getPenaltyChargesPortion());
        BigDecimal totalAccrualWriteoff = MathUtil.add(waivedFee, waivedPenalty);

        if (MathUtil.isGreaterThanZero(totalAccrualWriteoff)) {
            LoanTransaction accrualWriteoffTransaction = LoanTransaction.accrualWriteoffTransaction(loan, loan.getOffice(),
                    waiveTransaction.getTransactionDate(), totalAccrualWriteoff, null, waivedFee, waivedPenalty,
                    externalIdFactory.create());
            LoanTransaction savedAccrualWriteoffTransaction = this.loanTransactionRepository.save(accrualWriteoffTransaction);
            this.loanTransactionRepository.flush(); // Flush to ensure ID is available for journal entry posting
            loan.addLoanTransaction(savedAccrualWriteoffTransaction);
            loanJournalEntryPoster.postJournalEntriesForLoanTransaction(savedAccrualWriteoffTransaction, false, false);
        }
    }
}

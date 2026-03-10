package com.wallet.service;

import com.wallet.error.ErrorCode;
import com.wallet.error.WalletException;
import com.wallet.model.Account;
import com.wallet.model.AccountOwner;
import com.wallet.model.AccountStatus;
import com.wallet.model.Transaction;
import com.wallet.repository.port.AccountRepositoryPort;
import com.wallet.repository.port.IdempotencyPort;
import com.wallet.repository.port.ReadOnlyAccountRepositoryPort;
import com.wallet.repository.port.ReadOnlyTransactionRepositoryPort;
import com.wallet.repository.port.TransactionRepositoryPort;
import com.wallet.repository.port.UnitOfWork;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WalletServiceTest {

    @Mock UnitOfWork unitOfWork;
    @Mock ReadOnlyAccountRepositoryPort readAccountRepo;
    @Mock ReadOnlyTransactionRepositoryPort readTxnRepo;
    @Mock AccountRepositoryPort acctRepo;
    @Mock TransactionRepositoryPort txnRepo;
    @Mock IdempotencyPort idempotencyPort;

    WalletService service;
    IdempotencyService idempotencyService;

    private static final UUID ACCOUNT_ID = UUID.randomUUID();
    private static final UUID TXN_ID = UUID.randomUUID();
    private static final String CLIENT_ID = "test-client";
    private static final String TRANSACTION_ID = "txn-001";

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        idempotencyService = new IdempotencyService(idempotencyPort);
        service = new WalletService(unitOfWork, readAccountRepo, readTxnRepo, idempotencyService);

        // Default: idempotency check returns empty (no cached response)
        lenient().when(idempotencyPort.check(anyString(), anyString(), anyString()))
                .thenReturn(Maybe.empty());
        lenient().when(idempotencyPort.record(anyString(), anyString(), anyString()))
                .thenReturn(Single.just(true));
        lenient().when(idempotencyPort.setResponseId(anyString(), anyString(), any()))
                .thenReturn(Completable.complete());

        // Default stubs for methods called eagerly by switchIfEmpty fallback paths
        lenient().when(acctRepo.findById(any())).thenReturn(Maybe.empty());

        UnitOfWork.Repositories repos = mock(UnitOfWork.Repositories.class);
        lenient().when(repos.accounts()).thenReturn(acctRepo);
        lenient().when(repos.transactions()).thenReturn(txnRepo);

        lenient().when(unitOfWork.execute(any(Function.class))).thenAnswer(invocation -> {
            Function<UnitOfWork.Repositories, Maybe<?>> work = invocation.getArgument(0);
            return work.apply(repos);
        });
    }

    // ==================== Helpers ====================

    private Account makeAccount(long postedBalance, long pendingDebit, long pendingCredit,
                                AccountStatus status) {
        return new Account(ACCOUNT_ID, CLIENT_ID, "USD", postedBalance, pendingDebit,
                pendingCredit, status, null, 0L, false, 0L, 1L,
                OffsetDateTime.now(), OffsetDateTime.now());
    }

    private Account makeAccount(long postedBalance, AccountStatus status) {
        return makeAccount(postedBalance, 0L, 0L, status);
    }

    private Transaction makeTxn(Transaction.Type type, Transaction.Status status, long amount) {
        return new Transaction(TXN_ID, ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID,
                type, status, amount, "USD", null, null, amount,
                null, null, OffsetDateTime.now(), OffsetDateTime.now());
    }

    private Transaction makeTxnWithExpiry(Transaction.Status status, OffsetDateTime expiresAt) {
        return new Transaction(TXN_ID, ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID,
                Transaction.Type.DEBIT, status, 1000L, "USD", null, null, 1000L,
                expiresAt, null, OffsetDateTime.now(), OffsetDateTime.now());
    }

    private Transaction makeCommittedTxn(Transaction.Type type, long amount) {
        return new Transaction(TXN_ID, ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID,
                type, Transaction.Status.COMMITTED, amount, "USD", 5000L,
                null, null, null, null, OffsetDateTime.now(), OffsetDateTime.now());
    }

    // ==================== Amount Validation ====================

    @Nested
    class AmountValidation {
        @Test
        void rejectsZeroAmount() {
            service.credit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID, 0L, "USD", null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.INVALID_REQUEST);
        }

        @Test
        void rejectsNegativeAmount() {
            service.debit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID, -100L, "USD", null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.INVALID_REQUEST);
        }

        @Test
        void rejectsAmountExceedingMax() {
            service.credit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID,
                            1_000_000_000_000L, "USD", null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.AMOUNT_TOO_LARGE);
        }
    }

    // ==================== Credit ====================

    @Nested
    class CreditTests {
        @Test
        void creditSuccess() {
            Account account = makeAccount(10000L, AccountStatus.ACTIVE);
            Transaction txn = makeCommittedTxn(Transaction.Type.CREDIT, 5000L);

            when(acctRepo.creditBalance(ACCOUNT_ID, 5000L, "USD"))
                    .thenReturn(Maybe.just(account));
            when(txnRepo.insert(any(Transaction.class)))
                    .thenReturn(Single.just(txn));

            service.credit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID, 5000L, "USD", null)
                    .test()
                    .assertValue(t -> t.getType() == Transaction.Type.CREDIT)
                    .assertComplete();
        }

        @Test
        void creditAccountNotFound() {
            when(acctRepo.creditBalance(any(), anyLong(), anyString()))
                    .thenReturn(Maybe.empty());
            when(acctRepo.findById(ACCOUNT_ID)).thenReturn(Maybe.empty());

            service.credit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID, 5000L, "USD", null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.ACCOUNT_NOT_FOUND);
        }

        @Test
        void creditCurrencyMismatch() {
            Account eurAccount = new Account(ACCOUNT_ID, CLIENT_ID, "EUR",
                    0L, 0L, 0L, AccountStatus.ACTIVE, null, 0L, false, 0L, 1L,
                    OffsetDateTime.now(), OffsetDateTime.now());

            when(acctRepo.creditBalance(ACCOUNT_ID, 5000L, "USD"))
                    .thenReturn(Maybe.empty());
            when(acctRepo.findById(ACCOUNT_ID)).thenReturn(Maybe.just(eurAccount));

            service.credit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID, 5000L, "USD", null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.CURRENCY_MISMATCH);
        }

        @Test
        void creditIdempotentReplay() {
            Transaction existing = makeCommittedTxn(Transaction.Type.CREDIT, 5000L);

            when(acctRepo.creditBalance(any(), anyLong(), anyString()))
                    .thenReturn(Maybe.empty());
            when(acctRepo.findById(ACCOUNT_ID))
                    .thenReturn(Maybe.just(makeAccount(10000L, AccountStatus.ACTIVE)));
            // The insert throws duplicate, but the service catches it via the repo layer
            when(txnRepo.insert(any()))
                    .thenReturn(Single.error(new WalletException(ErrorCode.DUPLICATE_TRANSACTION)));
            when(readTxnRepo.findByClientAndTxnId(CLIENT_ID, TRANSACTION_ID))
                    .thenReturn(Maybe.just(existing));

            // creditBalance returns empty → resolveCreditFailure runs → finds account is ACTIVE
            // with no obvious issue → returns generic error. But if it's a duplicate,
            // handleIdempotency catches it.
            // Actually, let's set up the happy path where creditBalance succeeds but insert is dup
            when(acctRepo.creditBalance(ACCOUNT_ID, 5000L, "USD"))
                    .thenReturn(Maybe.just(makeAccount(15000L, AccountStatus.ACTIVE)));

            service.credit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID, 5000L, "USD", null)
                    .test()
                    .assertValue(t -> t.getAmount() == 5000L)
                    .assertComplete();
        }
    }

    // ==================== Debit ====================

    @Nested
    class DebitTests {
        @Test
        void debitSuccess() {
            Account account = makeAccount(10000L, AccountStatus.ACTIVE);
            Transaction txn = makeCommittedTxn(Transaction.Type.DEBIT, 3000L);

            when(acctRepo.debitBalance(ACCOUNT_ID, 3000L, "USD"))
                    .thenReturn(Maybe.just(account));
            when(txnRepo.insert(any(Transaction.class)))
                    .thenReturn(Single.just(txn));

            service.debit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID, 3000L, "USD", null)
                    .test()
                    .assertValue(t -> t.getType() == Transaction.Type.DEBIT)
                    .assertComplete();
        }

        @Test
        void debitInsufficientFunds() {
            Account account = makeAccount(1000L, AccountStatus.ACTIVE);

            when(acctRepo.debitBalance(ACCOUNT_ID, 5000L, "USD"))
                    .thenReturn(Maybe.empty());
            when(acctRepo.findById(ACCOUNT_ID)).thenReturn(Maybe.just(account));

            service.debit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID, 5000L, "USD", null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.INSUFFICIENT_FUNDS);
        }

        @Test
        void debitCurrencyMismatch() {
            Account eurAccount = new Account(ACCOUNT_ID, CLIENT_ID, "EUR",
                    10000L, 0L, 0L, AccountStatus.ACTIVE, null, 0L, false, 0L, 1L,
                    OffsetDateTime.now(), OffsetDateTime.now());

            when(acctRepo.debitBalance(ACCOUNT_ID, 5000L, "USD"))
                    .thenReturn(Maybe.empty());
            when(acctRepo.findById(ACCOUNT_ID)).thenReturn(Maybe.just(eurAccount));

            service.debit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID, 5000L, "USD", null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.CURRENCY_MISMATCH);
        }

        @Test
        void debitAccountNotActive() {
            Account frozen = makeAccount(10000L, AccountStatus.FROZEN);

            when(acctRepo.debitBalance(ACCOUNT_ID, 5000L, "USD"))
                    .thenReturn(Maybe.empty());
            when(acctRepo.findById(ACCOUNT_ID)).thenReturn(Maybe.just(frozen));

            service.debit(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID, 5000L, "USD", null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.ACCOUNT_NOT_ACTIVE);
        }
    }

    // ==================== Update Status ====================

    @Nested
    class UpdateStatusTests {
        @Test
        void validTransition() {
            Account active = makeAccount(0L, AccountStatus.ACTIVE);
            Account frozen = makeAccount(0L, AccountStatus.FROZEN);

            when(acctRepo.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Maybe.just(active));
            when(acctRepo.updateStatus(ACCOUNT_ID, "FROZEN")).thenReturn(Maybe.just(frozen));

            service.updateStatus(ACCOUNT_ID, AccountStatus.FROZEN)
                    .test()
                    .assertValue(a -> a.getStatus() == AccountStatus.FROZEN)
                    .assertComplete();
        }

        @Test
        void invalidTransition() {
            Account closed = makeAccount(0L, AccountStatus.CLOSED);
            when(acctRepo.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Maybe.just(closed));

            service.updateStatus(ACCOUNT_ID, AccountStatus.ACTIVE)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.INVALID_STATUS_TRANSITION);
        }

        @Test
        void closeWithNonZeroBalanceRejected() {
            Account withBalance = makeAccount(5000L, AccountStatus.ACTIVE);
            when(acctRepo.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Maybe.just(withBalance));

            service.updateStatus(ACCOUNT_ID, AccountStatus.CLOSED)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.ACCOUNT_BALANCE_NOT_ZERO);
        }

        @Test
        void accountNotFound() {
            when(acctRepo.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Maybe.empty());

            service.updateStatus(ACCOUNT_ID, AccountStatus.FROZEN)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.ACCOUNT_NOT_FOUND);
        }
    }

    // ==================== Commit Hold ====================

    @Nested
    class CommitHoldTests {
        @Test
        void commitSuccess() {
            Transaction pending = makeTxn(Transaction.Type.DEBIT, Transaction.Status.PENDING, 5000L);
            Account updated = makeAccount(5000L, AccountStatus.ACTIVE);
            Transaction committed = makeTxn(Transaction.Type.DEBIT, Transaction.Status.COMMITTED, 5000L);

            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(pending));
            when(acctRepo.commitDebitHold(ACCOUNT_ID, 5000L, 5000L))
                    .thenReturn(Maybe.just(updated));
            when(txnRepo.updateStatus(TXN_ID, Transaction.Status.COMMITTED, 5000L, 5000L))
                    .thenReturn(Maybe.just(committed));

            service.commitHold(TXN_ID, null)
                    .test()
                    .assertValue(t -> t.getStatus() == Transaction.Status.COMMITTED)
                    .assertComplete();
        }

        @Test
        void commitNotFound() {
            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.empty());

            service.commitHold(TXN_ID, null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.TRANSACTION_NOT_FOUND);
        }

        @Test
        void commitNotPending() {
            Transaction committed = makeTxn(Transaction.Type.DEBIT, Transaction.Status.COMMITTED, 5000L);
            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(committed));

            service.commitHold(TXN_ID, null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.HOLD_NOT_PENDING);
        }

        @Test
        void commitExpiredHold() {
            Transaction expired = makeTxnWithExpiry(
                    Transaction.Status.PENDING, OffsetDateTime.now().minusHours(1));
            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(expired));

            service.commitHold(TXN_ID, null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.HOLD_EXPIRED);
        }

        @Test
        void commitAmountExceedsHold() {
            Transaction pending = makeTxn(Transaction.Type.DEBIT, Transaction.Status.PENDING, 3000L);
            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(pending));

            service.commitHold(TXN_ID, 5000L)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.COMMIT_EXCEEDS_HOLD);
        }

        @Test
        void partialCommitSuccess() {
            Transaction pending = makeTxn(Transaction.Type.DEBIT, Transaction.Status.PENDING, 5000L);
            Account updated = makeAccount(7000L, AccountStatus.ACTIVE);
            Transaction committed = makeTxn(Transaction.Type.DEBIT, Transaction.Status.COMMITTED, 3000L);

            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(pending));
            when(acctRepo.commitDebitHold(ACCOUNT_ID, 3000L, 5000L))
                    .thenReturn(Maybe.just(updated));
            when(txnRepo.updateStatus(TXN_ID, Transaction.Status.COMMITTED, 3000L, 7000L))
                    .thenReturn(Maybe.just(committed));

            service.commitHold(TXN_ID, 3000L)
                    .test()
                    .assertComplete();
        }
    }

    // ==================== Void Hold ====================

    @Nested
    class VoidHoldTests {
        @Test
        void voidSuccess() {
            Transaction pending = makeTxn(Transaction.Type.DEBIT, Transaction.Status.PENDING, 5000L);
            Account updated = makeAccount(10000L, AccountStatus.ACTIVE);
            Transaction voided = makeTxn(Transaction.Type.DEBIT, Transaction.Status.VOIDED, 5000L);

            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(pending));
            when(acctRepo.voidDebitHold(ACCOUNT_ID, 5000L))
                    .thenReturn(Maybe.just(updated));
            when(txnRepo.updateStatus(TXN_ID, Transaction.Status.VOIDED, 5000L, null))
                    .thenReturn(Maybe.just(voided));

            service.voidHold(TXN_ID)
                    .test()
                    .assertValue(t -> t.getStatus() == Transaction.Status.VOIDED)
                    .assertComplete();
        }

        @Test
        void voidNotPending() {
            Transaction committed = makeTxn(Transaction.Type.DEBIT, Transaction.Status.COMMITTED, 5000L);
            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(committed));

            service.voidHold(TXN_ID)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.HOLD_NOT_PENDING);
        }

        @Test
        void voidNotFound() {
            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.empty());

            service.voidHold(TXN_ID)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.TRANSACTION_NOT_FOUND);
        }
    }

    // ==================== Reversals ====================

    @Nested
    class ReversalTests {
        @Test
        void reverseSuccess() {
            Transaction original = makeCommittedTxn(Transaction.Type.DEBIT, 5000L);
            Account updated = makeAccount(15000L, AccountStatus.ACTIVE);
            Transaction reversal = makeCommittedTxn(Transaction.Type.CREDIT, 5000L);

            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(original));
            when(txnRepo.sumReversalAmounts(TXN_ID)).thenReturn(Single.just(0L));
            when(acctRepo.creditBalance(ACCOUNT_ID, 5000L, "USD"))
                    .thenReturn(Maybe.just(updated));
            when(txnRepo.insert(any(Transaction.class)))
                    .thenReturn(Single.just(reversal));

            service.reverse(TXN_ID, CLIENT_ID, "rev-001", null, null)
                    .test()
                    .assertValue(t -> t.getType() == Transaction.Type.CREDIT)
                    .assertComplete();
        }

        @Test
        void cannotReverseReversal() {
            Transaction reversal = new Transaction(TXN_ID, ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID,
                    Transaction.Type.CREDIT, Transaction.Status.COMMITTED, 5000L, "USD",
                    5000L, UUID.randomUUID(), null, null, null,
                    OffsetDateTime.now(), OffsetDateTime.now());

            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(reversal));

            service.reverse(TXN_ID, CLIENT_ID, "rev-001", null, null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.CANNOT_REVERSE_REVERSAL);
        }

        @Test
        void cannotReversePending() {
            Transaction pending = makeTxn(Transaction.Type.DEBIT, Transaction.Status.PENDING, 5000L);
            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(pending));

            service.reverse(TXN_ID, CLIENT_ID, "rev-001", null, null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.CANNOT_REVERSE_PENDING);
        }

        @Test
        void reversalExceedsOriginal() {
            Transaction original = makeCommittedTxn(Transaction.Type.DEBIT, 5000L);

            when(txnRepo.findByIdForUpdate(TXN_ID)).thenReturn(Maybe.just(original));
            when(txnRepo.sumReversalAmounts(TXN_ID)).thenReturn(Single.just(3000L));

            service.reverse(TXN_ID, CLIENT_ID, "rev-001", 3000L, null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.REVERSAL_EXCEEDS_ORIGINAL);
        }
    }

    // ==================== Owner Management ====================

    @Nested
    class OwnerTests {
        @Test
        void addSecondaryOwnerSuccess() {
            Account account = makeAccount(0L, AccountStatus.ACTIVE);
            AccountOwner owner = new AccountOwner(ACCOUNT_ID, "user-2",
                    AccountOwner.Role.SECONDARY, OffsetDateTime.now());

            when(acctRepo.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Maybe.just(account));
            when(acctRepo.countSecondaryOwners(ACCOUNT_ID)).thenReturn(Single.just(1));
            when(acctRepo.addOwner(ACCOUNT_ID, "user-2", "SECONDARY"))
                    .thenReturn(Single.just(owner));

            service.addSecondaryOwner(ACCOUNT_ID, "user-2")
                    .test()
                    .assertValue(o -> o.getUserId().equals("user-2"))
                    .assertComplete();
        }

        @Test
        void addSecondaryOwnerLimitExceeded() {
            Account account = makeAccount(0L, AccountStatus.ACTIVE);

            when(acctRepo.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Maybe.just(account));
            when(acctRepo.countSecondaryOwners(ACCOUNT_ID)).thenReturn(Single.just(2));

            service.addSecondaryOwner(ACCOUNT_ID, "user-3")
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.OWNER_LIMIT_EXCEEDED);
        }

        @Test
        void tooManySecondaryOwnersAtCreation() {
            service.createAccount(CLIENT_ID, "USD", "owner-1",
                            List.of("sec-1", "sec-2", "sec-3"),
                            null, 0L, false, 0L)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.OWNER_LIMIT_EXCEEDED);
        }
    }

    // ==================== Update Constraints ====================

    @Nested
    class UpdateConstraintsTests {
        @Test
        void updateConstraintsSuccess() {
            Account account = makeAccount(5000L, AccountStatus.ACTIVE);
            Account updated = new Account(ACCOUNT_ID, CLIENT_ID, "USD", 5000L, 0L, 0L,
                    AccountStatus.ACTIVE, 10000L, 0L, false, 0L, 2L,
                    OffsetDateTime.now(), OffsetDateTime.now());

            when(acctRepo.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Maybe.just(account));
            when(acctRepo.updateConstraints(ACCOUNT_ID, 10000L, 0L, false, 0L))
                    .thenReturn(Maybe.just(updated));

            service.updateConstraints(ACCOUNT_ID, 10000L, 0L, false, 0L)
                    .test()
                    .assertValue(a -> a.getMaxBalance() == 10000L)
                    .assertComplete();
        }

        @Test
        void updateConstraintsRejectsMaxBelowCurrentBalance() {
            Account account = makeAccount(5000L, AccountStatus.ACTIVE);

            when(acctRepo.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Maybe.just(account));

            service.updateConstraints(ACCOUNT_ID, 3000L, 0L, false, 0L)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.CONSTRAINT_CONFLICTS_WITH_BALANCE);
        }

        @Test
        void updateConstraintsRejectsMinAboveAvailableBalance() {
            // Account with 5000 posted, 3000 pending debit → available = 2000
            Account account = makeAccount(5000L, 3000L, 0L, AccountStatus.ACTIVE);

            when(acctRepo.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Maybe.just(account));

            service.updateConstraints(ACCOUNT_ID, null, 3000L, false, 0L)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.CONSTRAINT_CONFLICTS_WITH_BALANCE);
        }

        @Test
        void updateConstraintsAccountNotFound() {
            when(acctRepo.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Maybe.empty());

            service.updateConstraints(ACCOUNT_ID, 10000L, 0L, false, 0L)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.ACCOUNT_NOT_FOUND);
        }
    }

    // ==================== List Transactions ====================

    @Nested
    class ListTransactionsTests {
        @Test
        void listReturnsTransactions() {
            Account account = makeAccount(10000L, AccountStatus.ACTIVE);
            Transaction txn = makeCommittedTxn(Transaction.Type.CREDIT, 5000L);

            when(readAccountRepo.findById(ACCOUNT_ID)).thenReturn(Maybe.just(account));
            when(readTxnRepo.listByAccountId(ACCOUNT_ID, 50, 0))
                    .thenReturn(Single.just(List.of(txn)));

            service.listTransactions(ACCOUNT_ID, 50, 0)
                    .test()
                    .assertValue(list -> list.size() == 1)
                    .assertComplete();
        }

        @Test
        void listAccountNotFound() {
            when(readAccountRepo.findById(ACCOUNT_ID)).thenReturn(Maybe.empty());

            service.listTransactions(ACCOUNT_ID, 50, 0)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.ACCOUNT_NOT_FOUND);
        }
    }

    // ==================== Get Account ====================

    @Nested
    class GetAccountTests {
        @Test
        void getAccountSuccess() {
            Account account = makeAccount(10000L, AccountStatus.ACTIVE);
            AccountOwner owner = new AccountOwner(ACCOUNT_ID, "user-1",
                    AccountOwner.Role.PRIMARY, OffsetDateTime.now());

            when(readAccountRepo.findById(ACCOUNT_ID)).thenReturn(Maybe.just(account));
            when(readAccountRepo.findOwners(ACCOUNT_ID))
                    .thenReturn(Single.just(List.of(owner)));

            service.getAccount(ACCOUNT_ID)
                    .test()
                    .assertValue(a -> a.getPostedBalance() == 10000L
                            && a.getOwners().size() == 1)
                    .assertComplete();
        }

        @Test
        void getAccountNotFound() {
            when(readAccountRepo.findById(ACCOUNT_ID)).thenReturn(Maybe.empty());

            service.getAccount(ACCOUNT_ID)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.ACCOUNT_NOT_FOUND);
        }
    }

    // ==================== Create Hold ====================

    @Nested
    class CreateHoldTests {
        @Test
        void createDebitHoldSuccess() {
            Account account = makeAccount(10000L, AccountStatus.ACTIVE);
            Transaction pending = makeTxn(Transaction.Type.DEBIT, Transaction.Status.PENDING, 3000L);

            when(acctRepo.holdDebit(ACCOUNT_ID, 3000L, "USD"))
                    .thenReturn(Maybe.just(account));
            when(txnRepo.insert(any(Transaction.class)))
                    .thenReturn(Single.just(pending));

            service.createHold(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID,
                            Transaction.Type.DEBIT, 3000L, "USD", null, null)
                    .test()
                    .assertValue(t -> t.getStatus() == Transaction.Status.PENDING
                            && t.getType() == Transaction.Type.DEBIT)
                    .assertComplete();
        }

        @Test
        void createCreditHoldSuccess() {
            Account account = makeAccount(10000L, AccountStatus.ACTIVE);
            Transaction pending = makeTxn(Transaction.Type.CREDIT, Transaction.Status.PENDING, 2000L);

            when(acctRepo.holdCredit(ACCOUNT_ID, 2000L, "USD"))
                    .thenReturn(Maybe.just(account));
            when(txnRepo.insert(any(Transaction.class)))
                    .thenReturn(Single.just(pending));

            service.createHold(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID,
                            Transaction.Type.CREDIT, 2000L, "USD", null, null)
                    .test()
                    .assertValue(t -> t.getType() == Transaction.Type.CREDIT)
                    .assertComplete();
        }

        @Test
        void createHoldInsufficientFunds() {
            Account account = makeAccount(1000L, AccountStatus.ACTIVE);

            when(acctRepo.holdDebit(ACCOUNT_ID, 5000L, "USD"))
                    .thenReturn(Maybe.empty());
            when(acctRepo.findById(ACCOUNT_ID)).thenReturn(Maybe.just(account));

            service.createHold(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID,
                            Transaction.Type.DEBIT, 5000L, "USD", null, null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.INSUFFICIENT_FUNDS);
        }

        @Test
        void createHoldZeroAmountRejected() {
            service.createHold(ACCOUNT_ID, CLIENT_ID, TRANSACTION_ID,
                            Transaction.Type.DEBIT, 0L, "USD", null, null)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.INVALID_REQUEST);
        }
    }

    // ==================== Remove Owner ====================

    @Nested
    class RemoveOwnerTests {
        @Test
        void removeSecondaryOwnerSuccess() {
            AccountOwner owner = new AccountOwner(ACCOUNT_ID, "user-2",
                    AccountOwner.Role.SECONDARY, OffsetDateTime.now());

            when(acctRepo.findOwner(ACCOUNT_ID, "user-2")).thenReturn(Maybe.just(owner));
            when(acctRepo.removeOwner(ACCOUNT_ID, "user-2")).thenReturn(Completable.complete());

            service.removeSecondaryOwner(ACCOUNT_ID, "user-2")
                    .test()
                    .assertComplete();
        }

        @Test
        void cannotRemovePrimaryOwner() {
            AccountOwner primary = new AccountOwner(ACCOUNT_ID, "user-1",
                    AccountOwner.Role.PRIMARY, OffsetDateTime.now());

            when(acctRepo.findOwner(ACCOUNT_ID, "user-1")).thenReturn(Maybe.just(primary));

            service.removeSecondaryOwner(ACCOUNT_ID, "user-1")
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.CANNOT_REMOVE_PRIMARY_OWNER);
        }

        @Test
        void removeOwnerNotFound() {
            when(acctRepo.findOwner(ACCOUNT_ID, "user-99")).thenReturn(Maybe.empty());

            service.removeSecondaryOwner(ACCOUNT_ID, "user-99")
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.OWNER_NOT_FOUND);
        }
    }

    // ==================== Bulk Transact ====================

    @Nested
    class BulkTransactTests {
        @Test
        void bulkCreditAndDebitSuccess() {
            Account account = makeAccount(10000L, AccountStatus.ACTIVE);
            Transaction creditTxn = makeCommittedTxn(Transaction.Type.CREDIT, 5000L);
            Transaction debitTxn = makeCommittedTxn(Transaction.Type.DEBIT, 2000L);

            when(acctRepo.creditBalance(ACCOUNT_ID, 5000L, "USD"))
                    .thenReturn(Maybe.just(account));
            when(acctRepo.debitBalance(ACCOUNT_ID, 2000L, "USD"))
                    .thenReturn(Maybe.just(account));
            when(txnRepo.insert(any(Transaction.class)))
                    .thenReturn(Single.just(creditTxn), Single.just(debitTxn));

            List<WalletService.BulkEntry> entries = List.of(
                    new WalletService.BulkEntry(ACCOUNT_ID, CLIENT_ID, "bulk-1",
                            Transaction.Type.CREDIT, 5000L, "USD", null),
                    new WalletService.BulkEntry(ACCOUNT_ID, CLIENT_ID, "bulk-2",
                            Transaction.Type.DEBIT, 2000L, "USD", null)
            );

            service.bulkTransact(entries)
                    .test()
                    .assertValue(list -> list.size() == 2)
                    .assertComplete();
        }

        @Test
        void bulkRejectsZeroAmount() {
            List<WalletService.BulkEntry> entries = List.of(
                    new WalletService.BulkEntry(ACCOUNT_ID, CLIENT_ID, "bulk-1",
                            Transaction.Type.CREDIT, 0L, "USD", null)
            );

            service.bulkTransact(entries)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.INVALID_REQUEST);
        }

        @Test
        void bulkRejectsAmountTooLarge() {
            List<WalletService.BulkEntry> entries = List.of(
                    new WalletService.BulkEntry(ACCOUNT_ID, CLIENT_ID, "bulk-1",
                            Transaction.Type.CREDIT, 1_000_000_000_000L, "USD", null)
            );

            service.bulkTransact(entries)
                    .test()
                    .assertError(e -> e instanceof WalletException we
                            && we.getCode() == ErrorCode.AMOUNT_TOO_LARGE);
        }
    }

    // ==================== Hold Expiry ====================

    @Nested
    class HoldExpiryTests {
        @Test
        void processExpiredHoldsSuccess() {
            Transaction expiredHold = makeTxn(Transaction.Type.DEBIT, Transaction.Status.PENDING, 3000L);
            Transaction marked = makeTxn(Transaction.Type.DEBIT, Transaction.Status.EXPIRED, 3000L);
            Account updated = makeAccount(10000L, AccountStatus.ACTIVE);

            when(readTxnRepo.findExpiredHolds(100))
                    .thenReturn(Single.just(List.of(expiredHold)));
            when(txnRepo.markExpired(TXN_ID)).thenReturn(Maybe.just(marked));
            when(acctRepo.voidDebitHold(ACCOUNT_ID, 3000L))
                    .thenReturn(Maybe.just(updated));

            service.processExpiredHolds()
                    .test()
                    .assertComplete();
        }

        @Test
        void processExpiredHoldsNoneFound() {
            when(readTxnRepo.findExpiredHolds(100))
                    .thenReturn(Single.just(List.of()));

            service.processExpiredHolds()
                    .test()
                    .assertComplete();
        }
    }
}

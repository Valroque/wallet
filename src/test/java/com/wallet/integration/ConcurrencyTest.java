package com.wallet.integration;

import com.wallet.model.Transaction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class ConcurrencyTest extends TestBase {

    @Test
    void doubleSpendPrevention() throws Exception {
        UUID accountId = createTestAccount("USD", 10000);

        int threadCount = 10;
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);

        List<Future<Boolean>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            final int idx = i;
            futures.add(executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                try {
                    walletService.debit(accountId, "c1", "concurrent-debit-" + idx,
                            10000, "USD", null).blockingGet();
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }));
        }

        executor.shutdown();
        assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));

        long successes = futures.stream().filter(f -> {
            try { return f.get(); } catch (Exception e) { return false; }
        }).count();

        assertEquals(1, successes, "Exactly one debit should succeed for the full balance");

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(0L, account.getPostedBalance(), "Balance should be exactly 0 after successful debit");
        assertBalanceInvariant(accountId);
    }

    @Test
    void parallelCreditsAllSucceed() throws Exception {
        UUID accountId = createTestAccount("USD", 0);

        int threadCount = 10;
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);

        List<Future<Boolean>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            final int idx = i;
            futures.add(executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                try {
                    walletService.credit(accountId, "c1", "parallel-credit-" + idx,
                            1000, "USD", null).blockingGet();
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }));
        }

        executor.shutdown();
        assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));

        long successes = futures.stream().filter(f -> {
            try { return f.get(); } catch (Exception e) { return false; }
        }).count();

        assertEquals(10, successes, "All credits should succeed");

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(10000L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }

    @Test
    void concurrentCommitAndVoidOnSameHold() throws Exception {
        UUID accountId = createTestAccount("USD", 10000);

        var hold = walletService.createHold(accountId, "c1", "hold-race",
                Transaction.Type.DEBIT, 3000, "USD", null, null).blockingGet();

        int threadCount = 2;
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);

        Future<String> commitFuture = executor.submit(() -> {
            barrier.await(5, TimeUnit.SECONDS);
            try {
                walletService.commitHold(hold.getId(), null).blockingGet();
                return "COMMITTED";
            } catch (Exception e) {
                return "COMMIT_FAILED";
            }
        });

        Future<String> voidFuture = executor.submit(() -> {
            barrier.await(5, TimeUnit.SECONDS);
            try {
                walletService.voidHold(hold.getId()).blockingGet();
                return "VOIDED";
            } catch (Exception e) {
                return "VOID_FAILED";
            }
        });

        executor.shutdown();
        assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));

        String commitResult = commitFuture.get();
        String voidResult = voidFuture.get();

        // Exactly one should succeed
        assertTrue(
                ("COMMITTED".equals(commitResult) && "VOID_FAILED".equals(voidResult)) ||
                ("COMMIT_FAILED".equals(commitResult) && "VOIDED".equals(voidResult)),
                "Exactly one of commit/void should succeed. commit=" + commitResult + " void=" + voidResult
        );

        // Balance should be consistent either way
        var account = walletService.getAccount(accountId).blockingGet();
        if ("COMMITTED".equals(commitResult)) {
            assertEquals(7000L, account.getPostedBalance(), "Balance after commit");
        } else {
            assertEquals(10000L, account.getPostedBalance(), "Balance after void");
        }
        assertEquals(0L, account.getPendingDebit(), "No pending debits should remain");
        assertBalanceInvariant(accountId);
    }

    @Test
    void concurrentHoldAndDebitOnSameAccount() throws Exception {
        UUID accountId = createTestAccount("USD", 5000);

        int threadCount = 2;
        CyclicBarrier barrier = new CyclicBarrier(threadCount);
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);

        Future<Boolean> holdFuture = executor.submit(() -> {
            barrier.await(5, TimeUnit.SECONDS);
            try {
                walletService.createHold(accountId, "c1", "hold-conc",
                        Transaction.Type.DEBIT, 5000, "USD", null, null).blockingGet();
                return true;
            } catch (Exception e) {
                return false;
            }
        });

        Future<Boolean> debitFuture = executor.submit(() -> {
            barrier.await(5, TimeUnit.SECONDS);
            try {
                walletService.debit(accountId, "c1", "debit-conc", 5000, "USD", null).blockingGet();
                return true;
            } catch (Exception e) {
                return false;
            }
        });

        executor.shutdown();
        assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));

        boolean holdSucceeded = holdFuture.get();
        boolean debitSucceeded = debitFuture.get();

        // At most one should succeed (both try to use full balance)
        // Both could succeed if hold doesn't affect available balance check for debit...
        // Actually: hold reduces available_balance, debit checks available_balance.
        // If hold goes first: available=0, debit fails. If debit goes first: balance=0, hold fails.
        // Both could theoretically succeed in parallel, but the DB WHERE clause prevents it.
        assertFalse(holdSucceeded && debitSucceeded,
                "Both hold and debit should not succeed for the full balance");

        var account = walletService.getAccount(accountId).blockingGet();
        if (debitSucceeded) {
            assertEquals(0L, account.getPostedBalance());
            assertEquals(0L, account.getPendingDebit());
        } else if (holdSucceeded) {
            assertEquals(5000L, account.getPostedBalance());
            assertEquals(5000L, account.getPendingDebit());
        }
        assertBalanceInvariant(accountId);
    }
}

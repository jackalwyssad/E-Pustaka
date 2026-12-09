import assert from 'node:assert/strict';
import { test } from 'node:test';
import { creditPeriods, paymentStatus, reportWindow, DAY } from '../domain.js';

test('extends an active period and restarts an expired period', () => {
  const payments = [
    { id: 'a', activatedAt: DAY, refundedAmount: 0 },
    { id: 'b', activatedAt: 2 * DAY, refundedAmount: 0 }
  ];
  assert.equal(creditPeriods(payments).endsAt, 61 * DAY);
  payments[1].activatedAt = 45 * DAY;
  assert.equal(creditPeriods(payments).endsAt, 75 * DAY);
});

test('duplicate and fully refunded transactions do not add access time', () => {
  const a = { id: 'a', activatedAt: DAY };
  const b = { id: 'b', activatedAt: 2 * DAY, refundedAmount: 90_000 };
  assert.deepEqual(creditPeriods([a, b, a]), { startsAt: DAY, endsAt: 31 * DAY });
});

test('only confirmed QRIS matching the order and exact price can activate access', () => {
  const payment = {
    order_id: 'order-1', transaction_id: 'provider-1', gross_amount: '90000.00',
    currency: 'IDR', payment_type: 'qris', transaction_status: 'settlement', status_code: '200',
    fraud_status: 'accept'
  };
  assert.equal(paymentStatus(payment, 'order-1'), 'paid');
  assert.equal(paymentStatus({ ...payment, transaction_status: 'pending' }, 'order-1'), 'pending');
  assert.equal(paymentStatus({ ...payment, gross_amount: '90001.00' }, 'order-1'), 'syncing');
  assert.equal(paymentStatus({ ...payment, fraud_status: 'challenge' }, 'order-1'), 'syncing');
  assert.equal(paymentStatus(payment, 'order-2'), 'syncing');
});

test('inclusive dates in WIB have an exclusive next day boundary', () => {
  assert.deepEqual(reportWindow('2026-12-09', '2026-12-10'), {
    from: Date.parse('2026-12-08T17:00:00Z'),
    to: Date.parse('2026-12-10T17:00:00Z')
  });
  assert.deepEqual(reportWindow('2024-02-01', '2026-12-31'), {
    from: Date.parse('2024-01-31T17:00:00Z'),
    to: Date.parse('2026-12-31T17:00:00Z')
  });
  assert.throws(() => reportWindow('2026-02-30', '2026-03-01'));
  assert.throws(() => reportWindow('2026-12-10', '2026-12-09'));
});

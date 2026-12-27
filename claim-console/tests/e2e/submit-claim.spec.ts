import { test, expect } from '@playwright/test';

test.describe('ClaimFlow Console - Submit Claim', () => {
  test.beforeEach(async ({ page }) => {
    await page.goto('/');
  });

  test('should submit a claim and show it in the claim list', async ({ page }) => {
    const uniqueSuffix = Math.floor(Math.random() * 100000).toString().padStart(5, '0');
    const uniquePolicy = 'POL-' + uniqueSuffix;
    // Fill out the claim form
    await page.locator('#policyNumber').fill(uniquePolicy);
    await page.locator('#claimantName').fill('Test Claimant');
    await page.locator('#incidentDate').fill('2026-12-20');
    await page.locator('#claimedAmountCents').fill('5000');
    await page.locator('#description').fill('Test collision claim');

    // Capture screenshot after form fill
    await page.screenshot({ path: 'tests/e2e/screenshots/claim-form-filled.png', fullPage: true });

    // Submit the claim
    await page.locator('button[type="submit"]').click();

    // Should show success notification
    await expect(page.locator('.toast-success, .alert-success')).toContainText('submitted');

    // Claim should appear in the list
    await expect(page.locator('.claim-row').filter({ hasText: uniquePolicy })).toContainText('Test Claimant');

    // Capture screenshot after claim submission
    await page.screenshot({ path: 'tests/e2e/screenshots/claim-submitted.png', fullPage: true });
  });

  test('should show validation errors for empty required fields', async ({ page }) => {
    // Try to submit empty form
    await page.locator('button[type="submit"]').click();

    // Capture screenshot after submit attempt
    await page.screenshot({ path: 'tests/e2e/screenshots/claim-validation-error.png', fullPage: true });

    // HTML5 validation should prevent submission
    const policyInput = page.locator('#policyNumber');
    await expect(policyInput).toHaveAttribute('required');
  });

  test('should generate a new idempotency key', async ({ page }) => {
    const keyBefore = await page.locator('#idempotencyKey').textContent();
    await page.locator('button').filter({ hasText: 'New key' }).click();
    const keyAfter = await page.locator('#idempotencyKey').textContent();
    expect(keyAfter).not.toBe(keyBefore);
  });
});

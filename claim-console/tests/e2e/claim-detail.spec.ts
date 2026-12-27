import { test, expect } from '@playwright/test';

test.describe('ClaimFlow Console - Claim Detail', () => {
  test.beforeEach(async ({ page }) => {
    await page.goto('/');
  });

  test('should navigate to claim detail from claim list row', async ({ page }) => {
    const uniqueSuffix = Math.floor(Math.random() * 100000).toString().padStart(5, '0');
    const uniquePolicy = 'POL-' + uniqueSuffix;

    await page.locator('#policyNumber').fill(uniquePolicy);
    await page.locator('#claimantName').fill('Detail Claimant');
    await page.locator('#incidentDate').fill('2026-12-20');
    await page.locator('#claimedAmountCents').fill('5000');
    await page.locator('#description').fill('Detail test claim');

    // Capture screenshot after form fill
    await page.screenshot({ path: 'tests/e2e/screenshots/claim-detail-form-filled.png', fullPage: true });

    // Submit the claim
    await page.locator('button[type="submit"]').click();

    // Wait for claim to appear in list
    await expect(page.locator('.claim-row').filter({ hasText: uniquePolicy })).toBeVisible();

    // Click the claim row to navigate to detail
    await page.locator('.claim-row').filter({ hasText: uniquePolicy }).first().click();

    // Should navigate to claim detail page
    await expect(page).toHaveURL(/\/claims\//);
    await expect(page.locator('h1')).toContainText('Claim');
    await expect(page.locator('.timeline')).toBeVisible();

    // Capture screenshot of claim detail page
    await page.screenshot({ path: 'tests/e2e/screenshots/claim-detail-view.png', fullPage: true });
  });

  test('should show timeline with received step', async ({ page }) => {
    const uniqueSuffix = Math.floor(Math.random() * 100000).toString().padStart(5, '0');
    const uniquePolicy = 'POL-' + uniqueSuffix;

    await page.locator('#policyNumber').fill(uniquePolicy);
    await page.locator('#claimantName').fill('Timeline Claimant');
    await page.locator('#incidentDate').fill('2026-12-20');
    await page.locator('#claimedAmountCents').fill('5000');
    await page.locator('#description').fill('Timeline test claim');

    await page.screenshot({ path: 'tests/e2e/screenshots/claim-timeline-form-filled.png', fullPage: true });

    await page.locator('button[type="submit"]').click();

    await page.locator('.claim-row').filter({ hasText: uniquePolicy }).first().click();

    // Timeline should show claim received
    await expect(page.locator('.timeline-step').first()).toContainText('Claim received');

    // Capture screenshot of timeline
    await page.screenshot({ path: 'tests/e2e/screenshots/claim-timeline-view.png', fullPage: true });
  });
});

import { test, expect } from '@playwright/test';

test.describe('ClaimFlow Console - Dead Letter Queue', () => {
  test.beforeEach(async ({ page }) => {
    await page.goto('/');
  });

  test('should show dead letter panels with counts', async ({ page }) => {
    await expect(page.locator('h2').filter({ hasText: 'Dead letters' })).toBeVisible();
    await expect(page.locator('.dead-letter-queue').first()).toBeVisible();
    await expect(page.locator('.dead-letter-queue').nth(1)).toBeVisible();

    // Capture screenshot of dead letter panels
    await page.screenshot({ path: 'tests/e2e/screenshots/dead-letter-panels.png', fullPage: true });
  });

  test('should navigate to dead letter queue page', async ({ page }) => {
    // Navigate to dead letters page
    await page.goto('/operations/dead-letters');

    await expect(page.locator('h2').filter({ hasText: 'Dead letters' })).toBeVisible();
    await expect(page.locator('.dead-letter-columns')).toBeVisible();

    // Capture screenshot of dead letter queue page
    await page.screenshot({ path: 'tests/e2e/screenshots/dead-letter-queue-page.png', fullPage: true });
  });
});

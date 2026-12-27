import { test, expect } from '@playwright/test';

test.describe('ClaimFlow Console - Claims Workspace', () => {
  test.beforeEach(async ({ page }) => {
    await page.goto('/');
  });

  test('should load the claims dashboard with metrics and panels', async ({ page }) => {
    await expect(page).toHaveTitle(/ClaimFlow/);

    // Main heading
    await expect(page.locator('h1')).toContainText('Claims operations');

    // Metrics cards
    await expect(page.locator('.metric-card').first()).toContainText('Claims received');
    await expect(page.locator('.metric-card').nth(1)).toContainText('Approved');
    await expect(page.locator('.metric-card').nth(2)).toContainText('Payments completed');
    await expect(page.locator('.metric-card').nth(3)).toContainText('Unreplayed dead letters');

    // Panels
    await expect(page.locator('.panel-heading h2').first()).toContainText('Submit a claim');
    await expect(page.locator('.panel-heading h2').nth(1)).toContainText('Recent claims');
    await expect(page.locator('.panel-heading h2').nth(2)).toContainText('Dead letters');
    await expect(page.locator('.panel-heading h2').nth(3)).toContainText('One-shot fault');

    // Service indicator shows live data
    await expect(page.locator('.service-indicator')).toContainText('Live service data');

    // Capture screenshot of full dashboard
    await page.screenshot({ path: 'tests/e2e/screenshots/dashboard-loaded.png', fullPage: true });
  });
});

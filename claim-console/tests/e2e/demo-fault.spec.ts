import { test, expect } from '@playwright/test';

test.describe('ClaimFlow Console - Demo Fault Panel', () => {
  test.beforeEach(async ({ page }) => {
    await page.goto('/');
  });

  test('should show demo fault status and arm button', async ({ page }) => {
    await expect(page.locator('h2').filter({ hasText: 'One-shot fault' })).toBeVisible();
    await expect(
      page.locator('.demo-panel .status-pill')
    ).toBeVisible();
    await expect(
      page.locator('.demo-panel button').filter({ hasText: /Arm next approval/ })
    ).toBeVisible();

    // Capture screenshot of demo fault panel
    await page.screenshot({ path: 'tests/e2e/screenshots/demo-fault-panel.png', fullPage: true });
  });

  test('should navigate to demo fault page', async ({ page }) => {
    await page.goto('/operations/demo-fault');
    await expect(page.locator('h2').filter({ hasText: 'One-shot fault' })).toBeVisible();

    // Capture screenshot of demo fault page
    await page.screenshot({ path: 'tests/e2e/screenshots/demo-fault-page.png', fullPage: true });
  });
});

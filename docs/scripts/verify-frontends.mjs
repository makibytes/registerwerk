import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
import { mkdir } from 'node:fs/promises';
import { chromium } from 'playwright';

// Use the documented browser origins: the backend's local CORS allowlist intentionally names
// localhost, while 127.0.0.1 is a different origin and should not silently bypass that policy.
const customerUrl = process.env.CUSTOMER_BASE_URL ?? 'http://localhost:44201';
const operatorUrl = process.env.OPERATOR_BASE_URL ?? 'http://localhost:44200';
const screenshotDir = process.env.BROWSER_SCREENSHOT_DIR ?? '/tmp/registerwerk-headless';
const customerEmail = process.env.CUSTOMER_SMOKE_EMAIL ?? 'maria.braun@nirgendbank-invest.example';
const issuerEmail = process.env.ISSUER_SMOKE_EMAIL ?? 'heinz.weber@musterhafen-capital.example';
const issuerPassword = process.env.ISSUER_SMOKE_PASSWORD ?? 'demo1234!';
const customerPassword = process.env.CUSTOMER_SMOKE_PASSWORD ?? 'demo1234!';
const operatorEmail = process.env.DEFAULT_ADMIN_EMAIL ?? 'admin@local';
const operatorPassword = process.env.DEFAULT_ADMIN_PASSWORD ?? 'changeme-please';

// The demo seeds its operator users (not the bootstrap admin) with this fixed authenticator secret
// (DemoDataSeeder.DEMO_TOTP_SECRET), so support-session step-up can be driven without a phone.
const supportEmail = process.env.SUPPORT_SMOKE_EMAIL ?? 'dual-control.admin@registerwerk-demo.internal';
const supportPassword = process.env.SUPPORT_SMOKE_PASSWORD ?? 'demo1234!';
const supportTotpSecret = process.env.SUPPORT_SMOKE_TOTP_SECRET ?? 'JBSWY3DPEHPK3PXP';
const approverEmail = process.env.APPROVER_SMOKE_EMAIL ?? 'compliance.officer@registerwerk-demo.internal';
const only = process.env.VERIFY_ONLY; // 'customer' | 'issuer' | 'operator' | 'impersonation' | 'wallets' | 'chain-crypto' — default: everything

function totp(secret, now = Date.now()) {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  const bits = [...secret.replaceAll('=', '').toUpperCase()].map((c) => alphabet.indexOf(c).toString(2).padStart(5, '0')).join('');
  const key = Buffer.from(bits.match(/.{8}/g).map((b) => Number.parseInt(b, 2)));
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(Math.floor(now / 30_000)));
  const h = createHmac('sha1', key).update(counter).digest();
  const o = h[19] & 15;
  return String((((h[o] & 0x7f) << 24) | (h[o + 1] << 16) | (h[o + 2] << 8) | h[o + 3]) % 1_000_000).padStart(6, '0');
}

// An authenticator code is accepted once per 30 s step, and at most one step ahead of the server's clock.
const usedTotpSteps = new Map();
async function unusedTotp(account, secret) {
  // The first use skips the current step, so that a run started shortly after another one does not replay its code.
  const now = Math.floor(Date.now() / 30_000);
  const step = Math.max(now, (usedTotpSteps.get(account) ?? now) + 1);
  const wait = (step - 1) * 30_000 - Date.now();
  if (wait > 0) await new Promise((resolve) => setTimeout(resolve, wait + 500));
  usedTotpSteps.set(account, step);
  return totp(secret, step * 30_000);
}

await mkdir(screenshotDir, { recursive: true });
const browser = await chromium.launch(process.env.CHROMIUM_PATH ? { executablePath: process.env.CHROMIUM_PATH } : {});

function monitor(page, origin, failures = []) {
  page.on('pageerror', (error) => failures.push(`page: ${error.message}`));
  page.on('console', (message) => {
    if (message.type() === 'error') failures.push(`console: ${message.text()}`);
  });
  page.on('response', (response) => {
    if (response.url().startsWith(origin) && response.status() >= 400) {
      failures.push(`HTTP ${response.status()}: ${response.url()}`);
    }
  });
  return failures;
}

async function settle(page) {
  await page.waitForLoadState('domcontentloaded');
  await page.waitForLoadState('networkidle', { timeout: 15_000 }).catch(() => {});
  await page.locator('app-root').waitFor({ state: 'visible' });
  await page.evaluate(() => document.fonts.ready);
}

async function assertVisualFoundation(page, label) {
  const result = await page.evaluate(() => {
    const root = document.querySelector('app-root');
    const icon = document.querySelector('mat-icon');
    const iconStyle = icon ? getComputedStyle(icon) : null;
    const rootBox = root?.getBoundingClientRect();
    return {
      rootWidth: rootBox?.width ?? 0,
      rootHeight: rootBox?.height ?? 0,
      horizontalOverflow: document.documentElement.scrollWidth - document.documentElement.clientWidth,
      fontFamily: getComputedStyle(document.body).fontFamily,
      iconFontFamily: iconStyle?.fontFamily ?? '',
      iconWidth: icon?.getBoundingClientRect().width ?? 0,
      iconHeight: icon?.getBoundingClientRect().height ?? 0,
      stylesheets: document.styleSheets.length,
    };
  });
  assert.ok(result.rootWidth > 300 && result.rootHeight > 200, `${label}: application root must be visible`);
  assert.ok(result.stylesheets > 0, `${label}: stylesheets must be loaded`);
  assert.match(result.fontFamily, /Manrope/i, `${label}: Manrope must be active`);
  assert.match(result.iconFontFamily, /Material Icons/i, `${label}: Material Icons font must be active`);
  assert.ok(result.iconWidth > 0 && result.iconHeight > 0, `${label}: icons must occupy visible space`);
  assert.ok(result.horizontalOverflow <= 1, `${label}: page must not overflow the desktop viewport`);
}

/** Retries a check for a few seconds: a dialog's controls settle one change-detection pass after it opens. */
async function eventually(check, message) {
  const deadline = Date.now() + 5_000;
  for (;;) {
    if (await check()) return;
    assert.ok(Date.now() < deadline, message);
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
}

async function visit(page, baseUrl, path, expectedText) {
  await page.goto(new URL(path, baseUrl).href, { waitUntil: 'domcontentloaded' });
  await settle(page);
  assert.ok(!new URL(page.url()).pathname.startsWith('/login'), `${path}: session must remain authenticated`);
  await page.getByText(expectedText, { exact: false }).first().waitFor({ state: 'visible' });
}

async function waitForDashboard(page, label, failures) {
  try {
    await page.waitForFunction(() => location.pathname === '/dashboard', undefined, { timeout: 30_000 });
  } catch (error) {
    const visibleText = (await page.locator('body').innerText()).replaceAll(/\s+/g, ' ').slice(0, 500);
    throw new Error(
      `${label} login did not reach the dashboard (URL: ${page.url()}). `
      + `Page: ${visibleText}. Runtime: ${failures.join('; ')}`,
      { cause: error },
    );
  }
}

async function submitLogin(page, button, loginUrl, label) {
  const responsePromise = page.waitForResponse(
    (response) => response.url().endsWith(loginUrl) && response.request().method() === 'POST',
  );
  await button.click();
  const response = await responsePromise;
  if (!response.ok()) {
    const submitted = response.request().postDataJSON();
    const body = await response.text();
    throw new Error(
      `${label} login returned HTTP ${response.status()} for ${submitted?.email ?? '<missing email>'} `
      + `(password length ${submitted?.password?.length ?? 0}): ${body}`,
    );
  }
}

async function verifyCustomer() {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const failures = [];
  try {
    await page.goto(new URL('/login', customerUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('#email').fill(customerEmail);
    await page.locator('#password').fill(customerPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Customer');
    await waitForDashboard(page, 'Customer', failures);
    await settle(page);
    monitor(page, new URL(customerUrl).origin, failures);
    await assertVisualFoundation(page, 'customer dashboard');
    await page.screenshot({ path: `${screenshotDir}/customer-dashboard.png`, fullPage: true });

    for (const [path, text] of [
      ['/positions', 'Positions'],
      ['/lending', 'Securities-backed Lending'],
      ['/investments', 'Investments'],
      ['/trading', 'Trading'],
    ]) {
      await visit(page, customerUrl, path, text);
      await assertVisualFoundation(page, `customer ${path}`);
    }

    // PARK-T2-20 interim: the lender side must not be advertised as KYC-free while it is under legal review.
    await visit(page, customerUrl, '/lending/supply', 'Lender-side eligibility is under legal review');
    for (const path of ['/lending', '/lending/supply']) {
      await visit(page, customerUrl, path, path === '/lending' ? 'Securities-backed Lending' : 'Supply & Earn');
      assert.ok(!/no KYC/i.test(await page.locator('body').innerText()), `${path} must not advertise "no KYC"`);
    }

    await visit(page, customerUrl, '/repo-desk', 'Repo Desk');
    await page.locator('[aria-label="Repo Desk summary"]').waitFor({ state: 'visible' });
    // Cash principal is shown per role and currency over open trades only (P8A-09), so the tile count varies.
    assert.ok(await page.locator('[aria-label="Repo Desk summary"] > div').count() >= 3, 'Repo Desk summary must render its KPI tiles');
    assert.ok(await page.locator('.rfq-panel').count() >= 2, 'Repo Desk must render the visible seeded RFQs');
    assert.ok(await page.getByText('New RFQ', { exact: true }).isVisible(), 'Repo Desk must expose RFQ creation');
    await assertVisualFoundation(page, 'customer Repo Desk');
    await page.screenshot({ path: `${screenshotDir}/customer-repo-desk.png`, fullPage: true });

    await page.setViewportSize({ width: 390, height: 844 });
    await page.waitForTimeout(250);
    const mobileOverflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    );
    assert.ok(mobileOverflow <= 1, 'Repo Desk must not overflow a mobile viewport');
    await page.screenshot({ path: `${screenshotDir}/customer-repo-desk-mobile.png`, fullPage: true });

    assert.deepEqual(failures, [], `Customer runtime failures:\n${failures.join('\n')}`);
  } catch (error) {
    await page.screenshot({ path: `${screenshotDir}/customer-failure.png`, fullPage: true });
    throw error;
  } finally {
    await context.close();
  }
}

async function verifyIssuer() {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const failures = [];
  try {
    await page.goto(new URL('/login', customerUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('#email').fill(issuerEmail);
    await page.locator('#password').fill(issuerPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Issuer');
    await waitForDashboard(page, 'Issuer', failures);
    await settle(page);
    monitor(page, new URL(customerUrl).origin, failures);
    await visit(page, customerUrl, '/issuances', 'Issuances');
    // The primary-market card sits on an approved or issued issuance: open the first one that shows it.
    const links = page.locator('a[href^="/issuances/"]');
    const count = await links.count();
    let found = false;
    for (let i = 0; i < count && !found; i++) {
      const href = await links.nth(i).getAttribute('href');
      if (!href || href.endsWith('/new')) continue;
      await visit(page, customerUrl, href, 'Issuance');
      found = (await page.getByText('Subscription orders', { exact: true }).count()) > 0;
    }
    assert.ok(found, 'An approved or issued issuance must show the issuer\'s Subscription orders card');
    await assertVisualFoundation(page, 'issuer subscription orders');
    await page.screenshot({ path: `${screenshotDir}/issuer-subscription-orders.png`, fullPage: true });
    assert.deepEqual(failures, [], `Issuer runtime failures:\n${failures.join('\n')}`);
  } catch (error) {
    await page.screenshot({ path: `${screenshotDir}/issuer-failure.png`, fullPage: true });
    throw error;
  } finally {
    await context.close();
  }
}

async function verifyOperator() {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const failures = [];
  try {
    await page.goto(new URL('/login', operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('input[formcontrolname="email"]').fill(operatorEmail);
    await page.locator('input[formcontrolname="password"]').fill(operatorPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Operator');
    await waitForDashboard(page, 'Operator', failures);
    await settle(page);
    monitor(page, new URL(operatorUrl).origin, failures);
    await assertVisualFoundation(page, 'operator dashboard');
    await page.screenshot({ path: `${screenshotDir}/operator-dashboard.png`, fullPage: true });

    for (const [path, text] of [
      ['/customers', 'Customers'],
      ['/assets', 'Assets'],
      ['/organizations', 'Organizations'],
    ]) {
      await visit(page, operatorUrl, path, text);
      await assertVisualFoundation(page, `operator ${path}`);
    }

    await visit(page, operatorUrl, '/registry', 'Entities and capital relationships');
    await page.locator('.graph-surface').waitFor({ state: 'visible' });
    assert.ok(await page.locator('.graph-node').count() >= 2, 'Relationship graph must render company nodes');
    assert.ok(await page.locator('.graph-lines path').count() >= 1, 'Relationship graph must render connecting paths');
    await assertVisualFoundation(page, 'operator relationship graph');
    await page.screenshot({ path: `${screenshotDir}/operator-relationship-graph.png`, fullPage: true });

    assert.deepEqual(failures, [], `Operator runtime failures:\n${failures.join('\n')}`);
  } catch (error) {
    await page.screenshot({ path: `${screenshotDir}/operator-failure.png`, fullPage: true });
    throw error;
  } finally {
    await context.close();
  }
}

/**
 * The customer portal's support-session journey, against the real backend: sign in as an operator,
 * pick a company, give a reason and an authenticator code, land on the customer's dashboard under the
 * read-only banner, then leave again. Also proves the two ways this has failed before are visible:
 * a wrong code is explained inline (not swallowed), and the form is on screen right after choosing.
 */
async function verifyImpersonation() {
  const context = await browser.newContext({ viewport: { width: 1280, height: 800 } });
  const page = await context.newPage();
  const failures = [];
  try {
    await page.goto(new URL('/login', customerUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('#email').fill(supportEmail);
    await page.locator('#password').fill(supportPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Support');
    await page.waitForURL('**/select-company', { timeout: 30_000 });
    await settle(page);
    monitor(page, new URL(customerUrl).origin, failures);
    // Expected, asserted-on refusals below are not runtime failures.
    const expectedRefusals = [];
    page.on('response', (response) => {
      if (response.url().endsWith('/api/v1/auth/step-up') && response.status() === 403) {
        expectedRefusals.push(`HTTP 403: ${response.url()}`);
      }
    });

    const rows = page.locator('button.entity-row');
    await rows.first().waitFor({ state: 'visible' });
    assert.ok(await rows.count() >= 2, 'the company picker must list the seeded companies');
    await page.screenshot({ path: `${screenshotDir}/support-picker.png`, fullPage: true });

    // Choosing a company must bring the session form into view immediately.
    const companyName = (await rows.first().locator('.entity-name').innerText()).trim();
    await rows.first().click();
    const form = page.locator('[aria-label="Start support session"]');
    await form.waitFor({ state: 'visible' });
    const box = await form.boundingBox();
    assert.ok(box && box.y >= 0 && box.y + box.height <= 800, 'the session form must be fully inside the viewport');
    assert.ok((await form.innerText()).includes(companyName), 'the form must name the chosen company');

    // A wrong authenticator code is explained on the form, not as a bare "Access denied".
    await page.getByLabel('Reason', { exact: true }).fill('Smoke test: verifying the support-session journey');
    await page.getByLabel('Authenticator code').fill('000000');
    await page.getByRole('button', { name: 'Start session' }).click();
    const alert = form.locator('[role="alert"]');
    await alert.waitFor({ state: 'visible' });
    assert.match(await alert.innerText(), /TOTP code|code/i, 'a wrong code must be explained on the form');
    assert.ok(!/^Access denied/i.test((await alert.innerText()).trim()), 'the message must be specific');
    await page.screenshot({ path: `${screenshotDir}/support-wrong-code.png`, fullPage: true });

    // The real code starts the session. A code is single-use per 30 s step, so use the next step's.
    usedTotpSteps.set(supportEmail, Math.floor(Date.now() / 30_000) + 1);
    await page.getByLabel('Authenticator code').fill(totp(supportTotpSecret, Date.now() + 30_000));
    await page.getByRole('button', { name: 'Start session' }).click();
    await page.waitForURL('**/dashboard', { timeout: 30_000 });
    await settle(page);
    await page.getByText('read-only support session', { exact: false }).first().waitFor({ state: 'visible' });
    assert.ok((await page.locator('body').innerText()).includes(companyName), 'the banner must name the impersonated company');
    await assertVisualFoundation(page, 'impersonated dashboard');
    await page.screenshot({ path: `${screenshotDir}/support-dashboard.png`, fullPage: true });

    // Leaving restores the operator's own session (the picker), and the picker works a second time.
    await page.getByRole('button', { name: /Exit impersonation/i }).click();
    await page.waitForURL('**/select-company', { timeout: 30_000 });
    await page.locator('button.entity-row').first().waitFor({ state: 'visible' });

    const unexpected = failures.filter((f) => !expectedRefusals.includes(f) && !f.includes('/api/v1/demo/onchain')
      && !/Failed to load resource: the server responded with a status of (403|404)/.test(f));
    assert.deepEqual(unexpected, [], `Support-session runtime failures:\n${unexpected.join('\n')}`);
  } catch (error) {
    await page.screenshot({ path: `${screenshotDir}/support-failure.png`, fullPage: true });
    throw error;
  } finally {
    await context.close();
  }
}

/**
 * The operator portal's wallet screens (keys, roles, algorithm badges), against the real backend. It reads the
 * seeded SoftHSM demo wallet and opens the dialogs and checks their validation; it submits nothing, because every
 * change of a wallet needs step-up and a second approver and the bootstrap admin has no authenticator.
 */
async function verifyWallets() {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const failures = [];
  const dialog = page.locator('mat-dialog-container');
  try {
    await page.goto(new URL('/login', operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('input[formcontrolname="email"]').fill(operatorEmail);
    await page.locator('input[formcontrolname="password"]').fill(operatorPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Operator');
    await waitForDashboard(page, 'Operator', failures);
    await settle(page);
    monitor(page, new URL(operatorUrl).origin, failures);

    // The list: an algorithm badge per wallet and the roles behind each default chip.
    await visit(page, operatorUrl, '/wallets', 'Operator signing wallets');
    const row = page.locator('tr', { hasText: 'Demo Operator (SoftHSM)' }).first();
    await row.waitFor({ state: 'visible' });
    await assertVisualFoundation(page, 'operator /wallets');
    assert.match(await row.locator('app-algorithm-badge').innerText(), /ecdsa-secp256k1/, 'The wallet row must show its key algorithm');
    assert.match(await row.innerText(), /\d+ roles/, 'The default chips must count the roles the wallet holds');
    await page.screenshot({ path: `${screenshotDir}/operator-wallets.png`, fullPage: true });

    // Attach an Ed25519 key: nothing can be submitted until the form is complete and consistent.
    await page.getByRole('button', { name: /Attach Ed25519 key/ }).click();
    await dialog.getByText('Attach Ed25519 key (Solana, Stellar)').waitFor({ state: 'visible' });
    const attach = dialog.getByRole('button', { name: /Verify & attach/ });
    await eventually(() => attach.isDisabled(), 'Attach must stay disabled for an empty form');
    await dialog.getByLabel('Wallet name').fill('Solana HSM');
    await dialog.getByLabel('KMS key reference').fill('projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1');
    await eventually(() => attach.isEnabled(), 'A cloud-KMS key needs only a name and a reference');
    await dialog.getByRole('radio', { name: /PKCS#11 token/ }).check();
    await eventually(() => attach.isDisabled(), 'A PKCS#11 token does not report its key: the public key is required');
    await dialog.getByLabel('Public key (32 bytes, hex)').fill('0x' + 'ab'.repeat(32));
    await dialog.getByLabel('PKCS#11 URI').fill('pkcs11:token=rw;object=sol');
    await eventually(() => attach.isEnabled(), 'A PKCS#11 key with its public key can be submitted');
    await page.waitForTimeout(450); // the dialog fades in
    await page.screenshot({ path: `${screenshotDir}/operator-wallets-attach-key.png` });
    await dialog.getByRole('button', { name: 'Cancel' }).click();
    await dialog.waitFor({ state: 'detached' });

    // Set as default: a role can be chosen, and the registry-bound roles are not offered on their own.
    await row.getByRole('button', { name: 'More actions' }).click();
    await page.getByRole('menuitem', { name: /Set as default/ }).click();
    await dialog.getByText('Role', { exact: true }).waitFor({ state: 'visible' });
    await dialog.getByRole('radio', { name: 'All roles of the chain' }).waitFor({ state: 'visible' });
    await dialog.getByRole('radio', { name: 'Claim issuer only' }).waitFor({ state: 'visible' });
    assert.equal(await dialog.getByRole('radio', { name: 'Deployer only' }).count(), 0, 'The deployer cannot be given on its own');
    await page.waitForTimeout(450); // the dialog fades in
    await page.screenshot({ path: `${screenshotDir}/operator-wallets-set-default.png` });
    await dialog.getByRole('button', { name: 'Cancel' }).click();
    await dialog.waitFor({ state: 'detached' });

    // The detail page: keys and roles.
    await row.getByRole('button', { name: 'More actions' }).click();
    await page.getByRole('menuitem', { name: /View details/ }).click();
    await page.getByRole('heading', { name: 'Keys' }).waitFor({ state: 'visible' });
    await settle(page);
    await assertVisualFoundation(page, 'operator wallet detail');
    const keys = page.getByRole('table', { name: 'Keys of this wallet' });
    assert.match(await keys.innerText(), /ecdsa-secp256k1[\s\S]*Primary \(signs\)[\s\S]*ACTIVE/, 'The primary key must be listed as active');
    const roles = page.getByRole('table', { name: 'Roles of this wallet per chain' });
    const roleText = await roles.innerText();
    for (const role of ['Deployer', 'Token owner', 'Token agent']) {
      assert.ok(roleText.includes(role), `The roles card must list ${role}`);
    }
    await page.screenshot({ path: `${screenshotDir}/operator-wallet-detail-keys.png`, fullPage: true });

    // Record a recovery key: the algorithm id and the public key are checked before anything is sent.
    await page.getByRole('button', { name: /Record key/ }).click();
    const record = dialog.getByRole('button', { name: 'Record key' });
    await eventually(() => record.isDisabled(), 'Record must stay disabled for an empty form');
    await dialog.getByLabel('Algorithm').fill('ml-dsa-65');
    await dialog.getByLabel('Public key (hex)').fill('not hex');
    await eventually(() => record.isDisabled(), 'A public key that is not hex must be refused');
    await dialog.getByLabel('Public key (hex)').fill('0xab12cd34');
    await eventually(() => record.isEnabled(), 'A recovery key held elsewhere needs an algorithm and its public key');
    await page.waitForTimeout(450); // the dialog fades in
    await page.screenshot({ path: `${screenshotDir}/operator-wallet-record-key.png` });
    await dialog.getByRole('button', { name: 'Cancel' }).click();
    await dialog.waitFor({ state: 'detached' });

    // The same two routes on a phone-sized screen: nothing may push the page wider than the viewport.
    await page.setViewportSize({ width: 390, height: 844 });
    await visit(page, operatorUrl, '/wallets', 'Operator signing wallets');
    await assertVisualFoundation(page, 'operator /wallets (mobile)');
    await page.screenshot({ path: `${screenshotDir}/operator-wallets-mobile.png`, fullPage: true });
    await page.locator('tr', { hasText: 'Demo Operator (SoftHSM)' }).first().getByRole('button', { name: 'More actions' }).click();
    await page.getByRole('menuitem', { name: /View details/ }).click();
    await page.getByRole('heading', { name: 'Keys' }).waitFor({ state: 'visible' });
    await settle(page);
    await assertVisualFoundation(page, 'operator wallet detail (mobile)');
    await page.screenshot({ path: `${screenshotDir}/operator-wallet-detail-mobile.png`, fullPage: true });

    assert.deepEqual(failures, [], `Wallet screen runtime failures:\n${failures.join('\n')}`);
  } catch (error) {
    await page.screenshot({ path: `${screenshotDir}/wallets-failure.png`, fullPage: true });
    throw error;
  } finally {
    await context.close();
  }
}

/**
 * A second approver's single-use token for one request, from the approver's own session (their own cookie jar, so
 * the signed-in operator page stays who it is).
 */
async function approverToken(action, target, targetBody) {
  const context = await browser.newContext();
  try {
    const post = async (path, data) => {
      const xsrf = (await context.cookies()).find((cookie) => cookie.name === 'XSRF-TOKEN')?.value;
      const response = await context.request.post(new URL(path, operatorUrl).href,
        { data, headers: xsrf ? { 'X-XSRF-TOKEN': xsrf } : {} });
      assert.ok(response.ok(), `approver ${path} returned HTTP ${response.status()}: ${await response.text()}`);
      return response.json();
    };
    // The public read that hands a browser its XSRF token.
    await context.request.get(new URL('/api/v1/public/auth/config', operatorUrl).href);
    await post('/api/v1/public/auth/login', { email: approverEmail, password: supportPassword });
    const code = await unusedTotp(approverEmail, supportTotpSecret);
    return (await post('/api/v1/auth/step-up', { code, method: 'TOTP', action, target, targetBody })).stepUpToken;
  } finally {
    await context.close();
  }
}

/**
 * The chain capability page and the emergency switch, against the real backend. Signed in as the demo's
 * TOTP-enrolled second admin, it changes one capability note under step-up and puts it back. What it checks about
 * the emergency switch follows the backend: with nothing declared broken neither portal may show a banner; with an
 * algorithm declared BROKEN (start the backend with it to exercise this) both must, and a break-glass window is
 * opened under dual control and closed again.
 */
async function verifyChainCrypto() {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const failures = [];
  const dialog = page.locator('mat-dialog-container');
  const confirmStepUp = async () => {
    await dialog.getByText('Step-Up Authentication Required').waitFor({ state: 'visible' });
    await dialog.getByLabel('Your TOTP code (6 digits)').fill(await unusedTotp(supportEmail, supportTotpSecret));
    await dialog.getByRole('button', { name: /Verify & Confirm/ }).click();
    await dialog.waitFor({ state: 'detached' });
  };
  let status;
  try {
    await page.goto(new URL('/login', operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('input[formcontrolname="email"]').fill(supportEmail);
    await page.locator('input[formcontrolname="password"]').fill(supportPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Second admin');
    await waitForDashboard(page, 'Second admin', failures);
    await settle(page);
    monitor(page, new URL(operatorUrl).origin, failures);

    const statusResponse = page.waitForResponse((response) => response.url().endsWith('/api/v1/crypto/status'));
    await visit(page, operatorUrl, '/chain-crypto', 'Chain capabilities');
    status = await (await statusResponse).json();
    const table = page.getByRole('table', { name: 'Chain capabilities' });
    await table.waitFor({ state: 'visible' });
    assert.match(await table.innerText(), /Externally owned account[\s\S]*ecdsa-secp256k1/, 'EVM chains list their EOA');
    await assertVisualFoundation(page, 'operator /chain-crypto');
    await page.screenshot({ path: `${screenshotDir}/operator-chain-crypto.png`, fullPage: true });

    // A pair nothing can sign yet cannot be activated; its note can be changed under step-up.
    const planned = table.locator('tr', { hasText: 'ml-dsa' }).first();
    assert.match(await planned.innerText(), /No adapter/, 'A post-quantum pair has no adapter yet');
    const editButton = planned.getByRole('button', { name: /^Edit / });
    let originalNote;
    for (const change of ['Browser check', null]) {
      await editButton.click();
      await dialog.getByLabel('Note').waitFor({ state: 'visible' });
      originalNote ??= await dialog.getByLabel('Note').inputValue();
      const note = change ?? originalNote;
      await dialog.getByRole('combobox', { name: 'Status' }).click();
      assert.equal(await page.getByRole('option', { name: 'Active' }).getAttribute('aria-disabled'), 'true',
        'A pair without an adapter must not be activatable');
      await page.keyboard.press('Escape');
      await dialog.getByLabel('Note').fill(note);
      await dialog.getByRole('button', { name: 'Continue' }).click();
      await confirmStepUp();
      await page.getByText('Capability saved').first().waitFor({ state: 'visible' });
      await eventually(async () => (await planned.innerText()).includes('Browser check') === (change !== null),
        `The saved note "${note}" must show in the table`);
    }
    assert.ok((await planned.innerText()).includes(originalNote), 'The original note must be back');

    const banner = page.locator('rw-crypto-alarm-banner [role="alert"]');
    if (status.level === 'BROKEN') {
      await banner.waitFor({ state: 'visible' });
      assert.match(await banner.innerText(), /Signature algorithm declared broken/, 'The operator banner must say why');
      await assertVisualFoundation(page, 'operator emergency banner');
      await page.screenshot({ path: `${screenshotDir}/operator-chain-crypto-broken.png`, fullPage: true });

      const algorithm = status.brokenAlgorithms[0];
      await page.getByRole('button', { name: /Open break-glass window/ }).click();
      const combobox = dialog.getByRole('combobox', { name: 'Algorithm' });
      if (status.brokenAlgorithms.length > 1) {
        await combobox.click();
        await page.getByRole('option', { name: algorithm }).click();
      }
      await dialog.getByLabel('Reason').fill('Browser check: pause tokens');
      await dialog.getByLabel('Minutes').fill('5');
      await dialog.getByRole('button', { name: 'Continue' }).click();
      const grant = { algorithm, reason: 'Browser check: pause tokens', minutes: 5 };
      const token = await approverToken('CRYPTO_ALGORITHM_OVERRIDE',
        'POST /api/v1/admin/crypto/algorithm-overrides', grant);
      await dialog.getByText('Manual fallback', { exact: false }).click();
      await dialog.getByLabel("Second approver's step-up token (JWT)").fill(token);
      await confirmStepUp();
      await page.getByText('Break-glass window opened').first().waitFor({ state: 'visible' });
      const windows = page.getByRole('table', { name: 'Break-glass windows' });
      await eventually(async () => /Browser check[\s\S]*Open/.test(await windows.innerText()), 'The window is listed as open');
      await eventually(async () => (await banner.innerText()).includes('Break-glass window open until'),
        'The banner must announce the open window');
      await page.screenshot({ path: `${screenshotDir}/operator-chain-crypto-break-glass.png`, fullPage: true });
      await windows.getByRole('button', { name: 'Close window' }).first().click();
      await confirmStepUp();
      await page.getByText('Break-glass window closed').first().waitFor({ state: 'visible' });
      await eventually(async () => !(await banner.innerText()).includes('Break-glass window open until'),
        'The banner must drop the closed window');
    } else {
      assert.equal(await banner.count(), 0, 'No banner while nothing is declared broken');
    }

    await page.setViewportSize({ width: 390, height: 844 });
    await visit(page, operatorUrl, '/chain-crypto', 'Chain capabilities');
    await page.getByRole('table', { name: 'Chain capabilities' }).waitFor({ state: 'visible' });
    await assertVisualFoundation(page, 'operator /chain-crypto (mobile)');
    await page.screenshot({ path: `${screenshotDir}/operator-chain-crypto-mobile.png`, fullPage: true });

    assert.deepEqual(failures, [], `Chain crypto runtime failures:\n${failures.join('\n')}`);
  } catch (error) {
    await page.screenshot({ path: `${screenshotDir}/chain-crypto-failure.png`, fullPage: true });
    throw error;
  } finally {
    await context.close();
  }
  await verifyCustomerEmergencyBanner(status);
}

/** The customer portal shows the banner exactly when something is declared broken, without the staff details. */
async function verifyCustomerEmergencyBanner(operatorStatus) {
  const context = await browser.newContext({ viewport: { width: 1280, height: 800 } });
  const page = await context.newPage();
  const failures = [];
  try {
    await page.goto(new URL('/login', customerUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('#email').fill(customerEmail);
    await page.locator('#password').fill(customerPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Customer');
    await waitForDashboard(page, 'Customer', failures);
    await settle(page);
    monitor(page, new URL(customerUrl).origin, failures);
    const statusResponse = page.waitForResponse((response) => response.url().endsWith('/api/v1/crypto/status'));
    await visit(page, customerUrl, '/positions', 'Positions');
    const status = await (await statusResponse).json();
    assert.equal(status.level, operatorStatus.level, 'Both portals must report the same level');
    assert.deepEqual([status.blockedChains, status.breakGlass], [[], []], 'Customers get no staff details');
    const banner = page.locator('rw-crypto-alarm-banner [role="alert"]');
    if (status.level === 'BROKEN') {
      await banner.waitFor({ state: 'visible' });
      assert.match(await banner.innerText(), /Ask your registry operator/, 'The customer banner must say what to do');
      await assertVisualFoundation(page, 'customer emergency banner');
      await page.screenshot({ path: `${screenshotDir}/customer-emergency-banner.png`, fullPage: true });
      await page.setViewportSize({ width: 390, height: 844 });
      await banner.waitFor({ state: 'visible' });
      await page.screenshot({ path: `${screenshotDir}/customer-emergency-banner-mobile.png`, fullPage: true });
    } else {
      assert.equal(await banner.count(), 0, 'No banner while nothing is declared broken');
    }
    assert.deepEqual(failures, [], `Customer banner runtime failures:\n${failures.join('\n')}`);
  } catch (error) {
    await page.screenshot({ path: `${screenshotDir}/customer-banner-failure.png`, fullPage: true });
    throw error;
  } finally {
    await context.close();
  }
}

try {
  if (!only || only === 'customer') await verifyCustomer();
  if (!only || only === 'issuer') await verifyIssuer();
  if (!only || only === 'operator') await verifyOperator();
  if (!only || only === 'impersonation') await verifyImpersonation();
  if (!only || only === 'wallets') await verifyWallets();
  if (!only || only === 'chain-crypto') await verifyChainCrypto();
  console.log(`Headless Chromium checks passed (${only ?? 'customer, issuer, operator, impersonation, wallets, chain-crypto'}). Screenshots: ${screenshotDir}`);
} finally {
  await browser.close();
}

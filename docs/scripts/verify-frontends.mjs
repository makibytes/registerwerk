import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
import { mkdir } from 'node:fs/promises';
import { chromium } from 'playwright';
import { screens } from './screens.mjs';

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
// The demo chain. Its unlocked development accounts 8 and 9 are used by no seeded holder: the wallet an executed
// key migration moves away from, and the wallet it moves to.
const anvilUrl = process.env.ANVIL_URL ?? 'http://localhost:48545';
const newWallet = process.env.KEY_MIGRATION_NEW_WALLET ?? '0xa0Ee7A142d267C1f36714E4a8F75612F20a79720';
const demoWallet = '0x70997970c51812dc3a010c7d01b50e0d17dc79c8'; // the demo investor's seeded wallet
const issuedWallet = '0x23618e81E3f5cdF7f54C3d65f7FBc0aBf5B21E8f';
// '1' moves real units on the demo chain (changes the demo data for good); otherwise the journey ends in a rejection.
const executeMigration = process.env.KEY_MIGRATION_EXECUTE === '1';
const only = process.env.VERIFY_ONLY; // 'customer' | 'issuer' | 'operator' | 'impersonation' | 'wallets' | 'chain-crypto' | 'holder-blocks' | 'connections' | 'identity-request' | 'offerings' | 'statements' | 'step-up-actions' | 'rate-fixing' | 'partial-redemption' | 'asset-screens' | 'all-screens' | 'key-migration' | 'dvp-trade' | 'audit-chain' — default: everything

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
    // Read all of them first: the list is gone once an issuance is open.
    const hrefs = await page.locator('a[href^="/issuances/"]')
      .evaluateAll((links) => links.map((link) => link.getAttribute('href')));
    let found = false;
    for (const href of hrefs) {
      if (found) break;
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

/** A user's own API session on the operator portal: a separate cookie jar, so no signed-in page changes. */
async function apiSession(email) {
  const context = await browser.newContext();
  const send = async (method, path, data, headers = {}) => {
    const xsrf = (await context.cookies()).find((cookie) => cookie.name === 'XSRF-TOKEN')?.value;
    const response = await context.request.fetch(new URL(path, operatorUrl).href,
      { method, data, headers: { ...(xsrf ? { 'X-XSRF-TOKEN': xsrf } : {}), ...headers } });
    const text = await response.text();
    assert.ok(response.ok(), `${email}: ${method} ${path} returned HTTP ${response.status()}: ${text}`);
    return text ? JSON.parse(text) : null;
  };
  // The public read that hands a browser its XSRF token.
  await send('GET', '/api/v1/public/auth/config');
  await send('POST', '/api/v1/public/auth/login', { email, password: supportPassword });
  return {
    send,
    upload: async (path, multipart) => {
      const xsrf = (await context.cookies()).find((cookie) => cookie.name === 'XSRF-TOKEN')?.value;
      const response = await context.request.post(new URL(path, operatorUrl).href,
        { multipart, headers: xsrf ? { 'X-XSRF-TOKEN': xsrf } : {} });
      assert.ok(response.ok(), `${email}: POST ${path} returned HTTP ${response.status()}: ${await response.text()}`);
      return response.json();
    },
    stepUp: async (binding = {}) => (await send('POST', '/api/v1/auth/step-up',
      { code: await unusedTotp(email, supportTotpSecret), method: 'TOTP', ...binding })).stepUpToken,
    close: () => context.close(),
  };
}

/** A second approver's single-use token for one request. */
async function approverToken(action, target, targetBody) {
  const approver = await apiSession(approverEmail);
  try {
    return await approver.stepUp({ action, target, targetBody });
  } finally {
    await approver.close();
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

/** An EIP-1193 wallet holding one of the demo chain's unlocked accounts, whose signatures the chain makes. */
async function injectWallet(context, account = newWallet) {
  await context.exposeFunction('demoChainRpc', async (method, params) => {
    const response = await fetch(anvilUrl, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ jsonrpc: '2.0', id: 1, method, params: params ?? [] }),
    });
    const body = await response.json();
    if (body.error) throw new Error(body.error.message);
    return body.result;
  });
  await context.addInitScript((address) => {
    window.ethereum = {
      request: async ({ method, params }) => (method === 'eth_requestAccounts' || method === 'eth_accounts'
        ? [address] : window.demoChainRpc(method, params)),
      on() {},
      removeListener() {},
    };
  }, account);
}

/**
 * A registry ERC-20 of its own, held by the demo investor at {@link issuedWallet} and issued through the operator
 * API. The demo's own bonds are plain mock tokens on the demo chain, without freeze or forced transfer.
 */
async function issueToken(units) {
  const admin = await apiSession(supportEmail);
  try {
    const assets = (await admin.send('GET', '/api/v1/assets?size=200')).content;
    const demoBond = assets.find((asset) => asset.name === 'Musterhafen Green Bond 2024');
    const demoHolders = (await admin.send('GET', `/api/v1/assets/${demoBond.id}/holders?size=200`)).content;
    const investorId = demoHolders.find((holder) => holder.walletAddress.toLowerCase() === demoWallet).investorId;

    const asset = await admin.send('POST', '/api/v1/assets', {
      issuerId: demoBond.issuerId, name: `Browser Check Note ${Date.now()}`, tokenStandard: 'ERC20', chain: 'ETHEREUM',
      network: 'TESTNET', onchainLevel: 'SIMPLE', jurisdiction: 'DE_EWPG', currency: 'EUR', issueSize: units,
      denomination: 1, issueDate: '2026-01-15', maturityDate: '2030-01-15',
    });
    await admin.send('POST', `/api/v1/assets/${asset.id}/submit`, {});
    await admin.send('POST', `/api/v1/assets/${asset.id}/approve`, {});
    let deployment = await admin.send('POST', `/api/v1/assets/${asset.id}/deploy`, { chain: 'ETHEREUM', network: 'TESTNET' });
    const path = `/api/v1/assets/${asset.id}/deployments/${deployment.id}`;
    for (let wait = 0; wait < 40 && deployment.deploymentStatus === 'PENDING'; wait++) {
      await new Promise((resolve) => setTimeout(resolve, 3_000));
      deployment = await admin.send('GET', path);
    }
    assert.equal(deployment.deploymentStatus, 'CONFIRMED', 'The token must deploy on the demo chain');

    await admin.send('POST', `/api/v1/assets/${asset.id}/holders`, {
      investorId, walletAddress: issuedWallet, nominalAmount: 0, acquisitionDate: '2026-01-15',
      instructingParty: 'ISSUER_TERMS_CHANGE', instructionReference: 'Browser check',
    }, { Authorization: `Bearer ${await admin.stepUp()}` });
    const dualControl = async (action, target, body) => {
      const second = await approverToken(action, `POST ${target}`, body);
      await admin.send('POST', target, body, {
        Authorization: `Bearer ${await admin.stepUp()}`,
        'X-Dual-Control-Token': second,
        'Idempotency-Key': `browser-check-${action}-${asset.id}`,
      });
    };
    await dualControl('WHITELIST_CHANGE', `${path}/admin/whitelist`, { address: issuedWallet });
    await new Promise((resolve) => setTimeout(resolve, 8_000)); // the whitelist entry has to be mined first
    await dualControl('ISSUER_MINT', `${path}/issuer/mint`, { toAddress: issuedWallet, amount: units });
    await admin.send('POST', `/api/v1/assets/${asset.id}/issue`, {});

    // Nothing can be moved before the indexer has read the mint.
    const history = async () => (await admin.send('GET', `${path}/history?size=5`)).content;
    for (let wait = 0; wait < 60 && !(await history()).length; wait++) {
      await new Promise((resolve) => setTimeout(resolve, 5_000));
    }
    assert.ok((await history()).length, 'The indexer must have read the mint');
  } finally {
    await admin.close();
  }
}

/**
 * A Sperrvermerk on the demo investor's wallet, against the real backend and the demo chain: the freeze has to arrive,
 * the operator portal has to show how far it got per deployment, and the block is lifted again afterwards.
 */
async function verifyHolderBlocks() {
  const admin = await apiSession(supportEmail);
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const failures = [];
  const dualControl = async (action, target, body) => {
    const second = await approverToken(action, `POST ${target}`, body);
    return admin.send('POST', target, body,
      { Authorization: `Bearer ${await admin.stepUp()}`, 'X-Dual-Control-Token': second });
  };
  let block;
  try {
    block = await dualControl('SPERRVERMERK_CREATE', '/api/v1/holder-blocks',
      { walletAddress: demoWallet, blockType: 'GERICHTSBESCHLUSS', legalBasis: 'Browser check' });
    const freezes = async () => (await admin.send('GET', '/api/v1/holder-blocks/freezes'))
      .filter((freeze) => freeze.holderBlockId === block.id);
    let sent = await freezes();
    for (let wait = 0; wait < 60 && !(sent.length && sent.every((f) => f.status !== 'SUBMITTED')); wait++) {
      await new Promise((resolve) => setTimeout(resolve, 3_000));
      sent = await freezes();
    }
    assert.ok(sent.some((f) => f.status === 'CONFIRMED'),
      `The freeze must be confirmed on the demo chain: ${JSON.stringify(sent.map((f) => [f.assetName, f.status, f.detail]))}`);

    await page.goto(new URL('/login', operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('input[formcontrolname="email"]').fill(operatorEmail);
    await page.locator('input[formcontrolname="password"]').fill(operatorPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Operator');
    await waitForDashboard(page, 'Operator', failures);
    await settle(page);
    monitor(page, new URL(operatorUrl).origin, failures);

    await visit(page, operatorUrl, '/compliance/holder-blocks', 'Holder Blocks');
    const row = page.locator('tr', { hasText: 'Browser check' }).first();
    await row.getByText(/\d+ of \d+ confirmed/).waitFor({ state: 'visible' });
    // The rows arrive after the table is first shown: the pager has to count them all the same.
    await page.locator('.mat-mdc-paginator-range-label', { hasText: /of [1-9]/ }).waitFor({ state: 'visible' });
    await assertVisualFoundation(page, 'operator /compliance/holder-blocks');
    await page.screenshot({ path: `${screenshotDir}/operator-holder-blocks.png`, fullPage: true });
    await row.getByRole('button', { name: /Chain status/ }).click();
    const dialog = page.locator('mat-dialog-container');
    await dialog.getByText('Frozen').first().waitFor({ state: 'visible' });
    assert.equal(await dialog.locator('tbody tr').count(), sent.length, 'One line per deployment the freeze was sent to');
    await page.waitForTimeout(600); // the dialog fades in
    await page.screenshot({ path: `${screenshotDir}/operator-holder-block-chain-status.png` });
    await dialog.getByRole('button', { name: 'Close' }).click();
    assert.deepEqual(failures, [], `holder blocks: ${failures.join('\n')}`);
  } finally {
    // The other journeys use this wallet.
    if (block) await dualControl('SPERRVERMERK_LIFT', `/api/v1/holder-blocks/${block.id}/lift`, { reason: 'Browser check done' });
    await context.close();
    await admin.close();
  }
}

/**
 * A connection between an issuer and an investor, against the real backend: the issuer's admin looks the investor up
 * and asks, the investor's company admin accepts, the issuer can then pick them in a holder request, the operator sees
 * it, and the issuer ends it again (which leaves no cool-down, so the run can be repeated).
 */
async function verifyConnections() {
  const issuerAdmin = 'heinz.weber@musterhafen-capital.example';
  const investorAdmin = 'stefan.koch@nirgendbank-invest.example';
  const investorName = 'Nirgendbank Invest AG';

  // An earlier run that stopped halfway may have left the pair open.
  const api = await apiSession(issuerAdmin);
  try {
    for (const open of (await api.send('GET', '/api/v1/connections/outgoing'))
      .filter((c) => c.target.name === investorName && ['REQUESTED', 'ACCEPTED'].includes(c.status))) {
      await api.send('POST', `/api/v1/connections/${open.id}/${open.status === 'ACCEPTED' ? 'revoke' : 'withdraw'}`, {});
    }
  } finally {
    await api.close();
  }

  const failures = [];
  const contexts = [];
  const signIn = async (url, email, password, label) => {
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
    contexts.push(context);
    const page = await context.newPage();
    await page.goto(new URL('/login', url).href, { waitUntil: 'domcontentloaded' });
    if (url === operatorUrl) {
      await page.locator('input[formcontrolname="email"]').fill(email);
      await page.locator('input[formcontrolname="password"]').fill(password);
    } else {
      await page.locator('#email').fill(email);
      await page.locator('#password').fill(password);
    }
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', label);
    await waitForDashboard(page, label, failures);
    await settle(page);
    monitor(page, new URL(url).origin, failures);
    return page;
  };

  try {
    const issuer = await signIn(customerUrl, issuerAdmin, issuerPassword, 'Issuer');
    await visit(issuer, customerUrl, '/connections', 'Find an investor');
    await issuer.getByLabel('Entity number or e-mail address').fill('DEMO-NI-001');
    await issuer.getByRole('button', { name: /Look up/ }).click();
    await issuer.getByRole('button', { name: 'Send request' }).waitFor({ state: 'visible' });
    await issuer.waitForTimeout(600); // the field label and button states animate
    await issuer.screenshot({ path: `${screenshotDir}/issuer-connection-lookup.png`, fullPage: true });
    await issuer.getByRole('button', { name: 'Send request' }).click();
    const sent = issuer.locator('.row', { hasText: investorName }).first();
    await sent.getByText('Waiting for an answer').waitFor({ state: 'visible' });
    await assertVisualFoundation(issuer, 'issuer /connections');
    await issuer.screenshot({ path: `${screenshotDir}/issuer-connections.png`, fullPage: true });

    const investor = await signIn(customerUrl, investorAdmin, customerPassword, 'Investor admin');
    await visit(investor, customerUrl, '/connections', 'Issuers who asked you');
    const asked = investor.locator('.row', { hasText: 'Musterhafen Capital AG' }).first();
    await asked.getByRole('button', { name: 'Accept' }).click();
    await asked.getByText('Connected').waitFor({ state: 'visible' });
    await assertVisualFoundation(investor, 'investor /connections');
    await investor.screenshot({ path: `${screenshotDir}/investor-connections.png`, fullPage: true });

    // The accepted investor can be picked in a holder request on an issued asset.
    await visit(issuer, customerUrl, '/issuances', 'Issuances');
    const links = issuer.locator('a[href^="/issuances/"]');
    const holderButton = issuer.getByRole('button', { name: /Request Holder Entry/ });
    await links.first().waitFor({ state: 'visible' });
    const hrefs = await links.evaluateAll((all) => all.map((a) => a.getAttribute('href')));
    let issued = false;
    for (const href of hrefs.filter((h) => !h.endsWith('/new'))) {
      await visit(issuer, customerUrl, href, 'Issuance');
      issued = (await holderButton.count()) > 0;
      if (issued) break;
    }
    assert.ok(issued, 'The issuer must have an issued asset to request a holder entry on');
    await holderButton.click();
    const dialog = issuer.locator('mat-dialog-container');
    await dialog.getByRole('combobox', { name: 'Connected investor' }).click();
    await issuer.getByRole('option', { name: new RegExp(investorName) }).click();
    await eventually(async () => /^[0-9a-f-]{36}$/.test(await dialog.getByLabel('Investor legal entity ID').inputValue()),
      'Picking a connected investor must fill in their ID');
    await issuer.waitForTimeout(600); // the list closes and the field label floats up
    await issuer.screenshot({ path: `${screenshotDir}/issuer-connected-investor.png` });
    await dialog.getByRole('button', { name: 'Cancel' }).click();

    const operator = await signIn(operatorUrl, operatorEmail, operatorPassword, 'Operator');
    await visit(operator, operatorUrl, '/connections', 'Connections');
    const listed = operator.locator('tr', { hasText: investorName }).first();
    await listed.getByText(/accepted/i).waitFor({ state: 'visible' });
    await assertVisualFoundation(operator, 'operator /connections');
    await operator.screenshot({ path: `${screenshotDir}/operator-connections.png`, fullPage: true });

    await visit(issuer, customerUrl, '/connections', 'Your investors');
    const connected = issuer.locator('.row', { hasText: investorName }).first();
    await connected.getByRole('button', { name: 'End connection' }).click();
    await connected.getByRole('button', { name: 'Yes, end it' }).click();
    await connected.getByText('Ended').waitFor({ state: 'visible' });
    assert.deepEqual(failures, [], `connections: ${failures.join('\n')}`);
  } finally {
    for (const context of contexts) await context.close();
  }
}

/**
 * A holder moves a wallet, against the real backend: filed in the customer portal and signed with the new wallet,
 * identity check in the operator portal, then a rejection, which leaves the demo data as it was. With
 * {@code KEY_MIGRATION_EXECUTE=1} it instead issues its own token first and moves it on the demo chain, with a second
 * operator's approval: run that on a stack that can be thrown away.
 */
async function verifyKeyMigration() {
  const customerContext = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  await injectWallet(customerContext);
  const customer = await customerContext.newPage();
  const operatorContext = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const operator = await operatorContext.newPage();
  const failures = [];
  const dialog = operator.locator('mat-dialog-container');
  const confirmStepUp = async () => {
    await dialog.getByText('Step-Up Authentication Required').waitFor({ state: 'visible' });
    await dialog.getByLabel('Your TOTP code (6 digits)').fill(await unusedTotp(supportEmail, supportTotpSecret));
    await dialog.getByRole('button', { name: /Verify & Confirm/ }).click();
    await dialog.waitFor({ state: 'detached' });
  };
  const oldWallet = executeMigration ? issuedWallet : demoWallet;
  try {
    if (executeMigration) await issueToken(700);
    await customer.goto(new URL('/login', customerUrl).href, { waitUntil: 'domcontentloaded' });
    await customer.locator('#email').fill(customerEmail);
    await customer.locator('#password').fill(customerPassword);
    await submitLogin(customer, customer.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Customer');
    await waitForDashboard(customer, 'Customer', failures);
    await settle(customer);
    monitor(customer, new URL(customerUrl).origin, failures);

    await visit(customer, customerUrl, '/positions', 'Positions');
    await customer.getByRole('link', { name: /Move to a new wallet/ }).click();
    await customer.getByRole('heading', { name: 'Your wallets in the register' }).waitFor({ state: 'visible' });
    await settle(customer);
    await assertVisualFoundation(customer, 'customer /key-migration');
    await customer.screenshot({ path: `${screenshotDir}/customer-key-migration.png`, fullPage: true });

    // A request left waiting by an earlier run is withdrawn first.
    const withdraw = customer.getByRole('button', { name: 'Withdraw' });
    if (await withdraw.count()) {
      await withdraw.first().click();
      await customer.getByText('The request has been withdrawn').waitFor({ state: 'visible' });
    }
    await customer.locator('.row', { hasText: oldWallet })
      .getByRole('button', { name: 'Move this wallet' }).click();
    await customer.getByLabel('New wallet address').fill(newWallet);
    await customer.getByLabel('What happened to the old key').fill('Browser check: the old key is no longer trusted');
    await customer.getByRole('button', { name: /Sign with browser wallet/ }).click();
    await eventually(async () => /^0x[0-9a-f]{130}$/i.test(await customer.getByLabel('Signature').inputValue()),
      'The new wallet must have signed the text');
    assert.match(await customer.locator('pre').innerText(), /Registerwerk holder key migration[\s\S]*to wallet: 0x/,
      'The signed text must be shown');
    await customer.screenshot({ path: `${screenshotDir}/customer-key-migration-sign.png`, fullPage: true });
    // Read the answer on its way to the page: the browser does not keep the body of a finished POST.
    let migration;
    await customer.route('**/api/v1/me/key-migrations', async (route) => {
      if (route.request().method() !== 'POST') return route.continue();
      const response = await route.fetch();
      if (response.status() === 201) migration = await response.json();
      return route.fulfill({ response });
    });
    await customer.getByRole('button', { name: 'Send request' }).click();
    await eventually(() => migration !== undefined, 'The request must be accepted');
    assert.equal(migration.newWalletProof, 'SIGNATURE', 'The signature must have been verified');
    await customer.getByText('Your request has been sent', { exact: false }).waitFor({ state: 'visible' });
    await customer.getByText('Waiting for your identity check').waitFor({ state: 'visible' });

    await operator.goto(new URL('/login', operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await operator.locator('input[formcontrolname="email"]').fill(supportEmail);
    await operator.locator('input[formcontrolname="password"]').fill(supportPassword);
    await submitLogin(operator, operator.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Second admin');
    await waitForDashboard(operator, 'Second admin', failures);
    await settle(operator);
    monitor(operator, new URL(operatorUrl).origin, failures);
    await visit(operator, operatorUrl, '/key-migrations', 'Migrations');
    // Newest first.
    const section = operator.locator('section.migration', { hasText: migration.oldWalletAddress }).first();
    await section.waitFor({ state: 'visible' });
    await assertVisualFoundation(operator, 'operator /key-migrations');
    await operator.screenshot({ path: `${screenshotDir}/operator-key-migrations-requested.png`, fullPage: true });

    await section.getByRole('button', { name: 'Record identity check' }).click();
    await dialog.getByRole('combobox', { name: 'Method' }).click();
    await operator.getByRole('option', { name: 'Video identification' }).click();
    await dialog.getByLabel('Where the evidence is filed').fill('Browser check, recording 1');
    await dialog.getByRole('button', { name: 'Continue' }).click();
    await confirmStepUp();
    await operator.getByText('Identity check recorded').first().waitFor({ state: 'visible' });
    await section.getByText('Waiting for approval').waitFor({ state: 'visible' });

    const state = async () => (await section.locator('.migration-head .pill').innerText()).trim();
    if (executeMigration) {
      const freeze = section.getByRole('button', { name: 'Freeze old wallet' });
      if (await freeze.count()) {
        await freeze.click();
        await operator.getByText('Freeze sent').first().waitFor({ state: 'visible' });
      }

      // Execute with a second approver; a standard that registers the new wallet first needs a second round.
      for (let round = 0; round < 4 && (await state()) !== 'Completed'; round++) {
        const send = section.getByRole('button', { name: /Move positions|Send what is due/ });
        const due = await section.locator('table .pill', { hasText: /PENDING|PREPARING/ }).count();
        if (round === 0 || due) {
          await send.click();
          const token = await approverToken('HOLDER_KEY_MIGRATION',
            `POST /api/v1/holder-key-migrations/${migration.id}/execute`);
          await dialog.getByText('Manual fallback', { exact: false }).click();
          await dialog.getByLabel("Second approver's step-up token (JWT)").fill(token);
          await confirmStepUp();
          await operator.getByText('Sent', { exact: true }).first().waitFor({ state: 'visible' });
        }
        // The indexer and the job confirm the transfer; ask until they have.
        for (let wait = 0; wait < 12 && (await state()) !== 'Completed'; wait++) {
          await new Promise((resolve) => setTimeout(resolve, 5_000));
          await section.getByRole('button', { name: 'Check the chain' }).click().catch(() => {});
          await settle(operator);
        }
      }
      await operator.screenshot({ path: `${screenshotDir}/operator-key-migrations-moved.png`, fullPage: true });
      assert.equal(await state(), 'Completed', `The migration did not complete: ${await section.innerText()}`);
    } else {
      await section.getByRole('button', { name: 'Move positions' }).waitFor({ state: 'visible' });
      await section.getByRole('button', { name: 'Reject' }).click();
      await dialog.getByLabel('Reason').fill('Browser check: not executed');
      await dialog.getByRole('button', { name: 'Continue' }).click();
      await confirmStepUp();
      await eventually(async () => (await state()) === 'Rejected', 'The rejected request must show as rejected');
    }
    const outcome = executeMigration ? 'Completed' : 'Rejected';

    await operator.setViewportSize({ width: 390, height: 844 });
    await visit(operator, operatorUrl, '/key-migrations', 'Migrations');
    await assertVisualFoundation(operator, 'operator /key-migrations (mobile)');
    await operator.screenshot({ path: `${screenshotDir}/operator-key-migrations-mobile.png`, fullPage: true });

    await visit(customer, customerUrl, '/key-migration', outcome);
    await customer.getByText(migration.newWalletAddress).first().waitFor({ state: 'visible' });
    await customer.screenshot({ path: `${screenshotDir}/customer-key-migration-outcome.png`, fullPage: true });
    await customer.setViewportSize({ width: 390, height: 844 });
    await customer.waitForTimeout(250);
    const overflow = await customer.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    );
    await customer.screenshot({ path: `${screenshotDir}/customer-key-migration-mobile.png`, fullPage: true });
    assert.ok(overflow <= 1, `customer /key-migration must not overflow a mobile viewport (${overflow}px)`);

    assert.deepEqual(failures, [], `Key migration runtime failures:\n${failures.join('\n')}`);
  } catch (error) {
    await customer.screenshot({ path: `${screenshotDir}/key-migration-customer-failure.png`, fullPage: true });
    await operator.screenshot({ path: `${screenshotDir}/key-migration-operator-failure.png`, fullPage: true });
    throw error;
  } finally {
    await customerContext.close();
    await operatorContext.close();
  }
}

/**
 * The registry issues a statement on the asset page and again from the statement list; the holder finds it under
 * "Register Statements"; anyone can check it without signing in.
 */
async function verifyStatements() {
  const investor = 'petra.zimmermann@elbmuster-asset.example';
  const assetName = 'Musterhafen Digital Equity Series A';

  const api = await apiSession(supportEmail);
  let assetId;
  try {
    assetId = (await api.send('GET', '/api/v1/assets?size=200')).content.find((a) => a.name === assetName)?.id;
  } finally {
    await api.close();
  }
  assert.ok(assetId, `${assetName} must exist`);

  const failures = [];
  const contexts = [];
  const signIn = async (url, email, password, label) => {
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
    contexts.push(context);
    const page = await context.newPage();
    await page.goto(new URL('/login', url).href, { waitUntil: 'domcontentloaded' });
    await page.locator(url === operatorUrl ? 'input[formcontrolname="email"]' : '#email').fill(email);
    await page.locator(url === operatorUrl ? 'input[formcontrolname="password"]' : '#password').fill(password);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', label);
    await waitForDashboard(page, label, failures);
    await settle(page);
    monitor(page, new URL(url).origin, failures);
    return page;
  };

  let operator;
  let holder;
  let visitor;
  try {
    operator = await signIn(operatorUrl, supportEmail, supportPassword, 'Operator');
    await visit(operator, operatorUrl, `/assets/${assetId}`, assetName);
    await operator.getByRole('tab', { name: 'Holders' }).click();
    const issued = operator.waitForResponse((r) => r.url().includes('/register-statements/holders/'));
    await operator.getByRole('button', { name: 'Issue statement' }).click();
    const statement = await (await issued).json();
    assert.ok(statement.id && statement.contentDigest, 'A statement must be issued for the individual entry');

    await visit(operator, operatorUrl, '/compliance/register-statements', 'Register Statements');
    const row = operator.locator('tr', { hasText: statement.id });
    await row.waitFor({ state: 'visible' });
    await operator.waitForTimeout(600);
    await assertVisualFoundation(operator, 'operator register statements');
    await operator.screenshot({ path: `${screenshotDir}/operator-register-statements.png`, fullPage: true });
    const reissued = operator.waitForResponse((r) => r.url().includes('/register-statements/holders/'));
    await row.getByRole('button', { name: 'Issue again' }).click();
    const second = await (await reissued).json();
    await operator.locator('tr', { hasText: second.id }).waitFor({ state: 'visible' });

    holder = await signIn(customerUrl, investor, customerPassword, 'Investor');
    await visit(holder, customerUrl, '/statements', 'Register Statements');
    const own = holder.locator('tr', { hasText: statement.id });
    await own.getByText(assetName).waitFor({ state: 'visible' });
    await assertVisualFoundation(holder, 'customer /statements');
    await holder.screenshot({ path: `${screenshotDir}/customer-statements.png`, fullPage: true });

    // The public check, in a browser with no session.
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
    contexts.push(context);
    visitor = await context.newPage();
    monitor(visitor, new URL(customerUrl).origin, failures);
    const link = new URL('/verify-statement', customerUrl);
    link.search = new URLSearchParams({ id: statement.id, digest: statement.contentDigest }).toString();
    await visitor.goto(link.href, { waitUntil: 'domcontentloaded' });
    await visitor.getByTestId('verify-match').waitFor({ state: 'visible' });
    await visitor.waitForTimeout(600);
    await assertVisualFoundation(visitor, 'public /verify-statement');
    await visitor.screenshot({ path: `${screenshotDir}/public-verify-statement.png`, fullPage: true });
    await visitor.getByLabel('Content digest').fill(`0x${'0'.repeat(64)}`);
    await visitor.getByTestId('verify-submit').click();
    await visitor.getByTestId('verify-mismatch').waitFor({ state: 'visible' });
    assert.ok(new URL(visitor.url()).pathname === '/verify-statement', 'The check must not ask for a sign-in');
    await settle(visitor);
    // The app asks who is signed in on every page; for a visitor the answer is 401, by design.
    assert.deepEqual(failures.filter((f) => !f.endsWith('/api/v1/auth/session') && !f.includes('status of 401')), [],
      'The statement journey must not raise errors');
  } catch (error) {
    await operator?.screenshot({ path: `${screenshotDir}/statements-operator-failure.png`, fullPage: true });
    await holder?.screenshot({ path: `${screenshotDir}/statements-holder-failure.png`, fullPage: true });
    await visitor?.screenshot({ path: `${screenshotDir}/statements-visitor-failure.png`, fullPage: true });
    console.error(failures.join('\n'));
    throw error;
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
  }
}

/** An investor picks an offering from a connected issuer, orders it and withdraws the order again. */
async function verifyOfferings() {
  const investor = 'petra.zimmermann@elbmuster-asset.example';
  const assetName = 'Musterhafen Digital Equity Series A';

  const api = await apiSession(investor);
  let offering;
  try {
    // An earlier run that stopped halfway may have left an order open.
    for (const order of (await api.send('GET', '/api/v1/me/orders')).filter((o) => o.status === 'SUBMITTED')) {
      await api.send('POST', `/api/v1/orders/${order.id}/cancel`, {});
    }
    offering = (await api.send('GET', '/api/v1/me/offerings')).find((o) => o.name === assetName);
  } finally {
    await api.close();
  }
  assert.ok(offering, `${assetName} must be on offer to an investor connected with its issuer`);
  assert.ok(offering.wallets.length, 'The demo holding must be a selectable settlement wallet');

  const failures = [];
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  let page;
  try {
    page = await context.newPage();
    await page.goto(new URL('/login', customerUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('#email').fill(investor);
    await page.locator('#password').fill(customerPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Investor');
    await waitForDashboard(page, 'Investor', failures);
    await settle(page);
    monitor(page, new URL(customerUrl).origin, failures);

    await visit(page, customerUrl, '/investments/orders', 'Offerings open to you');
    await page.getByTestId('order-offering').click();
    await page.getByRole('option', { name: new RegExp(assetName) }).click();
    const wallet = page.getByTestId('order-wallet');
    if (offering.wallets.length > 1) {
      await wallet.click();
      await page.getByRole('option', { name: offering.wallets[0] }).click();
    }
    await eventually(async () => (await wallet.textContent()).includes(offering.wallets[0]),
      'A settlement wallet must be selected');
    await page.getByTestId('order-amount').fill(String(Math.max(offering.minInvestment ?? 0, 10)));
    await page.waitForTimeout(600); // field labels and the select panel animate
    await assertVisualFoundation(page, 'customer /investments/orders');
    await page.screenshot({ path: `${screenshotDir}/customer-order-offering.png`, fullPage: true });
    await page.getByTestId('order-submit').click();

    const row = page.locator('tr', { hasText: assetName }).first();
    await row.getByRole('button', { name: 'Cancel' }).waitFor({ state: 'visible' });
    await page.waitForTimeout(600);
    await page.screenshot({ path: `${screenshotDir}/customer-order-submitted.png`, fullPage: true });
    await row.getByRole('button', { name: 'Cancel' }).click();
    await row.getByRole('button', { name: 'Cancel' }).waitFor({ state: 'detached' });
    await settle(page);
    assert.deepEqual(failures, [], 'The offering journey must not raise errors');
  } catch (error) {
    await page?.screenshot({ path: `${screenshotDir}/offerings-failure.png`, fullPage: true });
    console.error(failures.join('\n'));
    throw error;
  } finally {
    await context.close();
  }
}

/**
 * A company asks for its wallet to be entered in an ERC-3643 identity registry. The operator finds the request,
 * sends the registration under four eyes and then turns the request down; the company reads the reason. The demo
 * records no identity registry for its ERC-3643 token, so the registration itself must answer 404: that proves the
 * portal sent both tokens, bound to what it sent (a missing or wrong one is a 403).
 */
async function verifyIdentityRequest() {
  const investor = 'petra.zimmermann@elbmuster-asset.example';
  const wallet = '0x4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b1c2d3e'; // Elbmuster's holding of the demo equity token
  const reason = 'Browser check: not registered';

  // An earlier run that stopped halfway may have left the request open.
  const api = await apiSession(supportEmail);
  try {
    const open = await api.send('GET', '/api/v1/identity-registration-requests?size=200');
    for (const request of open.content.filter((r) => r.walletAddress === wallet)) {
      await api.send('POST', `/api/v1/identity-registration-requests/${request.id}/reject`,
        { reason: 'Left over from an earlier browser check' });
    }
  } finally {
    await api.close();
  }

  const failures = [];
  const contexts = [];
  const signIn = async (url, email, password, label) => {
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
    contexts.push(context);
    const page = await context.newPage();
    await page.goto(new URL('/login', url).href, { waitUntil: 'domcontentloaded' });
    await page.locator(url === operatorUrl ? 'input[formcontrolname="email"]' : '#email').fill(email);
    await page.locator(url === operatorUrl ? 'input[formcontrolname="password"]' : '#password').fill(password);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', label);
    await waitForDashboard(page, label, failures);
    await settle(page);
    monitor(page, new URL(url).origin, failures);
    return page;
  };

  let customer;
  let operator;
  try {
    customer = await signIn(customerUrl, investor, customerPassword, 'Investor');
    await visit(customer, customerUrl, '/investments', 'Investments');
    await customer.locator('tr', { hasText: 'Musterhafen Digital Equity Series A' })
      .locator('a[href*="/investments/"]').first().click();
    const card = customer.locator('.identity-card');
    await card.getByText('Wallet not in Identity Registry').waitFor({ state: 'visible' });
    await card.getByTestId('identity-request-start').click();
    await card.getByRole('button', { name: 'Submit Request' }).click();
    await card.getByTestId('identity-request-open').waitFor({ state: 'visible' });
    await assertVisualFoundation(customer, 'customer identity request');
    await card.screenshot({ path: `${screenshotDir}/customer-identity-request-open.png` });

    operator = await signIn(operatorUrl, supportEmail, supportPassword, 'Operator');
    await visit(operator, operatorUrl, '/compliance/identity-requests', 'Wallet Registrations');
    const row = operator.locator('tr', { hasText: wallet });
    await row.waitFor({ state: 'visible' });
    await assertVisualFoundation(operator, 'operator wallet registrations');
    await operator.screenshot({ path: `${screenshotDir}/operator-identity-requests.png`, fullPage: true });

    const dialog = operator.locator('mat-dialog-container');
    await row.getByRole('button', { name: 'Register' }).click();
    assert.equal(await dialog.getByLabel('Wallet Address').inputValue(), wallet, 'The wallet is prefilled');
    await eventually(async () => await dialog.getByRole('button', { name: 'Register' }).isEnabled(),
      'Company, chain and country must be prefilled');
    await dialog.getByRole('button', { name: 'Register' }).click();
    await dialog.getByText('Step-Up Authentication Required').waitFor({ state: 'visible' });
    const response = await confirmDualControl(operator, dialog, 'IDENTITY_REGISTRATION', '/identity-registry');
    assert.equal(response.status(), 404, `Registration without an identity registry: ${await response.text()}`);
    // That answer is expected; anything else still fails the run.
    await operator.waitForTimeout(500);
    for (let i = failures.length - 1; i >= 0; i--) {
      if (/identity-registry|status of 404/.test(failures[i])) failures.splice(i, 1);
    }

    await row.getByRole('button', { name: 'Reject' }).click();
    // A new dialog is in the DOM before Angular has bound it, and binding the field then clears what was typed.
    // The disabled button shows that the bindings are applied.
    const confirm = dialog.getByTestId('reject-identity-confirm');
    await eventually(() => confirm.isDisabled(), 'Reject needs a reason');
    await dialog.getByTestId('reject-identity-reason').fill(reason);
    await confirm.click();
    await row.waitFor({ state: 'detached' });

    await customer.reload({ waitUntil: 'domcontentloaded' });
    await settle(customer);
    await card.getByTestId('identity-request-rejected').getByText(reason).waitFor({ state: 'visible' });
    await card.screenshot({ path: `${screenshotDir}/customer-identity-request-rejected.png` });

    assert.deepEqual(failures, [], `Identity request runtime failures:\n${failures.join('\n')}`);
  } catch (error) {
    await customer?.screenshot({ path: `${screenshotDir}/identity-request-customer-failure.png`, fullPage: true });
    await operator?.screenshot({ path: `${screenshotDir}/identity-request-operator-failure.png`, fullPage: true });
    throw error;
  } finally {
    for (const context of contexts) await context.close();
  }
}

/**
 * Completes an open step-up dialog for a four-eyes action: the second approver signs exactly the request the dialog
 * shows, then the own code is entered. Returns the backend's answer to the POST whose path ends with `path`.
 */
async function confirmDualControl(page, dialog, action, path) {
  await dialog.getByText('Step-Up Authentication Required').waitFor({ state: 'visible' });
  // The target, then the JSON body (none for a request whose body is left out of the approval).
  const signed = await dialog.locator('.manual-fallback pre').textContent();
  const bodyStart = signed.indexOf('{');
  const token = await approverToken(action, (bodyStart < 0 ? signed : signed.slice(0, bodyStart)).trim(),
    bodyStart < 0 ? undefined : JSON.parse(signed.slice(bodyStart)));
  await dialog.getByText('Manual fallback', { exact: false }).click();
  await dialog.getByLabel("Second approver's step-up token (JWT)").fill(token);
  await dialog.getByLabel('Your TOTP code (6 digits)').fill(await unusedTotp(supportEmail, supportTotpSecret));
  const answered = page.waitForResponse((r) => r.url().endsWith(path) && r.request().method() === 'POST');
  await dialog.getByRole('button', { name: /Verify & Confirm/ }).click();
  return answered;
}

/**
 * Actions the operator portal once sent without any second-factor proof, so the backend always refused them:
 * keystore export, confidential viewer grant, claim issuance and organization registration. Each must now get past
 * the step-up check (a missing or wrong proof is a 403). Also: the order list names the investor.
 */
async function verifyStepUpActions() {
  const investor = 'petra.zimmermann@elbmuster-asset.example';
  const investorCompany = 'Elbmuster';
  const equityName = 'Musterhafen Digital Equity Series A';
  const confidentialName = 'Musterhafen Confidential Equity Token';
  const walletName = 'Browser check export';
  const fakeIdentity = '00000000-0000-4000-8000-000000000001';

  const failures = [];
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, acceptDownloads: true });
  const page = await context.newPage();
  const dialog = page.locator('mat-dialog-container');
  let api;
  let investorApi;
  let createdWallet;
  let createdOrder;
  /** An answer the demo data cannot make successful: drop the console noise it causes, keep everything else. */
  const expected = async (response, ...statuses) => {
    assert.ok(statuses.includes(response.status()),
      `${response.url()} answered HTTP ${response.status()}: ${await response.text()}`);
    if (response.status() < 400) return;
    await page.waitForTimeout(500);
    const path = new URL(response.url()).pathname;
    for (let i = failures.length - 1; i >= 0; i--) {
      if (failures[i].includes(path) || failures[i].includes(`status of ${response.status()}`)) failures.splice(i, 1);
    }
  };

  try {
    api = await apiSession(supportEmail);
    const wallets = await api.send('GET', '/api/v1/admin/wallets');
    let wallet = wallets.find((w) => w.type === 'EVM' && w.custodyType === 'SOFTWARE');
    if (!wallet) {
      const body = { name: walletName, type: 'EVM' };
      wallet = await api.send('POST', '/api/v1/admin/wallets/generate', body, {
        Authorization: `Bearer ${await api.stepUp()}`,
        'X-Dual-Control-Token': await approverToken('WALLET_GENERATE', 'POST /api/v1/admin/wallets/generate', body),
      });
      createdWallet = wallet;
    }

    const assets = (await api.send('GET', '/api/v1/assets?size=200')).content;
    const equity = assets.find((a) => a.name === equityName);
    const confidential = assets.find((a) => a.name === confidentialName);
    assert.ok(equity && confidential, 'The demo assets must exist');

    investorApi = await apiSession(investor);
    const offering = (await investorApi.send('GET', '/api/v1/me/offerings')).find((o) => o.name === equityName);
    assert.ok(offering?.wallets.length, 'The demo equity must be on offer to the investor');
    createdOrder = await investorApi.send('POST', `/api/v1/assets/${equity.id}/orders`,
      { walletAddress: offering.wallets[0], requestedAmount: Math.max(offering.minInvestment ?? 0, 10) });

    await page.goto(new URL('/login', operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('input[formcontrolname="email"]').fill(supportEmail);
    await page.locator('input[formcontrolname="password"]').fill(supportPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Operator');
    await waitForDashboard(page, 'Operator', failures);
    await settle(page);
    monitor(page, new URL(operatorUrl).origin, failures);

    // The order list names the investor's company.
    await page.goto(new URL(`/assets/${equity.id}`, operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.getByRole('tab', { name: 'Subscription Orders' }).click();
    const orders = page.locator('app-subscription-orders');
    await orders.locator('.so-row:not(.header)').first().waitFor({ state: 'visible' });
    assert.match(await orders.innerText(), new RegExp(investorCompany), 'The order list must name the investor');
    await page.waitForTimeout(600); // the tab slides in
    await assertVisualFoundation(page, 'operator subscription orders');
    await page.screenshot({ path: `${screenshotDir}/operator-subscription-orders.png`, fullPage: true });

    // Keystore export: the file arrives.
    await visit(page, operatorUrl, '/wallets', 'Operator signing wallets');
    await page.locator('tr', { hasText: wallet.name }).first().getByRole('button', { name: 'More actions' }).click();
    await page.getByRole('menuitem', { name: /Export keystore/ }).click();
    await dialog.getByLabel('Export password').fill('browser-check-Passw0rd!');
    await dialog.getByRole('button', { name: 'Export' }).click();
    const download = page.waitForEvent('download');
    await expected(await confirmDualControl(page, dialog, 'WALLET_KEYSTORE_EXPORT', '/export-keystore'), 200);
    assert.equal((await download).suggestedFilename(), `wallet-${wallet.name}.json`);

    // Confidential viewer grant. The demo token's address has no contract on any chain, so the grant itself may
    // be refused; what matters is that the proofs are accepted.
    await page.goto(new URL(`/assets/${confidential.id}`, operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.getByRole('tab', { name: 'Confidential Balances' }).click();
    const panel = page.locator('app-confidential-viewer-panel');
    await panel.getByLabel('Viewer address').fill('0x' + 'ab'.repeat(20));
    await page.waitForTimeout(600);
    await page.screenshot({ path: `${screenshotDir}/operator-confidential-viewer.png`, fullPage: true });
    await panel.getByRole('button', { name: /Add viewer/i }).click();
    await expected(await confirmDualControl(page, dialog, 'CONFIDENTIAL_VIEWER_GRANT', '/confidential-add-viewer'),
      202, 404, 409, 422, 502, 503);

    // Claim issuance. The demo deploys no ONCHAINID, so the list is served one that does not exist: the backend
    // answers 404 only after the step-up check.
    await page.route('**/api/v1/entities/*/onchain-identity', (route) => route.request().method() !== 'GET'
      ? route.continue()
      : route.fulfill({ json: [{ id: fakeIdentity, chainConfigId: fakeIdentity, chainIdentifier: 'browser-check',
          identityAddress: '0x' + '11'.repeat(20), syncStatus: 'READY', deployedAt: new Date().toISOString(),
          activeClaims: [] }] }));
    await page.goto(new URL(`/customers/${createdOrder.investorEntityId}`, operatorUrl).href,
      { waitUntil: 'domcontentloaded' });
    await page.getByRole('tab', { name: 'Identities' }).click();
    await page.getByRole('button', { name: 'Issue KYC Claim' }).click();
    await expected(await confirmDualControl(page, dialog, 'CLAIM_ISSUANCE', '/claims/kyc'), 404);
    await page.getByRole('button', { name: 'Issue AML Claim' }).click();
    await expected(await confirmDualControl(page, dialog, 'CLAIM_ISSUANCE', '/claims/aml'), 404);
    await page.unroute('**/api/v1/entities/*/onchain-identity');

    // Organization registration (single step-up), for a company and chain that are registered already: the
    // answer is a 409 that changes nothing, and it comes from behind the step-up check.
    const registration = (await api.send('GET', '/api/v1/org-identity/orgs?size=200')).content
      .find((o) => o.legalEntityId === createdOrder.investorEntityId);
    assert.ok(registration, 'The demo company must have an organization registration');
    const chain = (await api.send('GET', '/api/v1/admin/chains/health')).find((c) => c.id === registration.chainConfigId);
    assert.ok(chain, 'The chain of that registration must be listed');
    await visit(page, operatorUrl, '/organizations', 'Register organization');
    await page.getByRole('button', { name: 'Register organization' }).click();
    await dialog.getByLabel('Legal entity').click();
    await page.getByRole('option', { name: new RegExp(investorCompany) }).first().click();
    await dialog.getByLabel('Chain').click();
    await page.getByRole('option', { name: `${chain.displayName} (${chain.identifier})` }).click();
    await dialog.getByRole('button', { name: /^Register/ }).click();
    const codeDialog = dialog.filter({ hasText: 'Step-Up Authentication Required' });
    await codeDialog.getByLabel('Your TOTP code (6 digits)').fill(await unusedTotp(supportEmail, supportTotpSecret));
    const registered = page.waitForResponse((r) => r.url().endsWith('/org-identity/orgs') && r.request().method() === 'POST');
    await codeDialog.getByRole('button', { name: /Verify & Confirm/ }).click();
    await expected(await registered, 409);

    assert.deepEqual(failures, [], `Step-up action runtime failures:\n${failures.join('\n')}`);
  } catch (error) {
    await page.screenshot({ path: `${screenshotDir}/step-up-actions-failure.png`, fullPage: true });
    console.error(failures.join('\n'));
    throw error;
  } finally {
    if (createdOrder) await investorApi.send('POST', `/api/v1/orders/${createdOrder.id}/cancel`, {});
    if (createdWallet) {
      const target = `DELETE /api/v1/admin/wallets/${createdWallet.id}`;
      await api.send('DELETE', `/api/v1/admin/wallets/${createdWallet.id}`, undefined, {
        Authorization: `Bearer ${await api.stepUp()}`,
        'X-Dual-Control-Token': await approverToken('WALLET_DELETE', target),
      });
    }
    await investorApi?.close();
    await api?.close();
    await context.close();
  }
}

/**
 * A floating-rate coupon has no amount until the operator records its reference rate with a second approver. The terms
 * are set on an asset that is not issued yet, so they can be replaced and the check can run again on the same stack.
 */
async function verifyRateFixing() {
  const failures = [];
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const api = await apiSession(supportEmail);
  try {
    const listed = await api.send('GET', '/api/v1/assets?size=100');
    const assets = listed.content ?? listed;
    const asset = assets.find((a) => ['DRAFT', 'PENDING_APPROVAL', 'APPROVED'].includes(a.status)
      && !['ERC4626', 'ERC7540'].includes(a.tokenStandard));
    assert.ok(asset, 'The demo data needs an asset that is not issued yet');
    // A recorded rate is kept for the same index, so switch to the other one to start unfixed again.
    const current = await api.send('GET', `/api/v1/assets/${asset.id}/bond-terms`);
    const referenceRate = current?.referenceRate === 'EURIBOR_6M' ? 'EURIBOR_3M' : 'EURIBOR_6M';
    const month = 30 * 24 * 3600 * 1000;
    const day = (time) => new Date(time).toISOString().slice(0, 10);
    await api.send('POST', `/api/v1/assets/${asset.id}/bond-terms`, {
      faceValue: 1000, currencyIso: 'EUR', issueDate: day(Date.now() - month), maturityDate: day(Date.now() + 24 * month),
      referenceRate, spread: 0.01, paymentFrequency: 'SEMI_ANNUAL', dayCount: 'ACT_360', callable: false,
    }, { Authorization: `Bearer ${await api.stepUp()}` });

    await page.goto(new URL('/login', operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('input[formcontrolname="email"]').fill(supportEmail);
    await page.locator('input[formcontrolname="password"]').fill(supportPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Operator');
    await waitForDashboard(page, 'Operator', failures);
    await settle(page);
    monitor(page, new URL(operatorUrl).origin, failures);

    await page.goto(new URL(`/assets/${asset.id}`, operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.getByRole('tab', { name: 'Corporate Actions' }).click();
    const first = page.locator('app-coupon-schedule tbody tr').first();
    await first.waitFor({ state: 'visible' });
    assert.match(await first.innerText(), /awaiting fixing/, 'An unfixed coupon has no amount');
    page.once('dialog', (prompt) => prompt.accept('2.9'));
    await first.getByRole('button', { name: 'Record rate' }).click();
    const answer = await confirmDualControl(page, page.locator('mat-dialog-container'), 'COUPON_RATE_FIXING', '/fixing');
    assert.equal(answer.status(), 200, `Recording the rate answered HTTP ${answer.status()}: ${await answer.text()}`);
    await first.getByText('2.90 %').waitFor({ state: 'visible' });
    // 1000 x (2.9 % + 1 %) x days/360: the period is about half a year, so about 19.
    const { amountPerUnit, dayCountFraction } = await answer.json();
    assert.ok(Math.abs(amountPerUnit - 1000 * 0.039 * dayCountFraction) < 1e-9, `Unexpected amount ${amountPerUnit}`);
    assert.doesNotMatch(await first.innerText(), /awaiting fixing/);
    await page.waitForTimeout(600); // the tab slides in
    await assertVisualFoundation(page, 'operator coupon rate fixing');
    await page.screenshot({ path: `${screenshotDir}/operator-rate-fixing.png`, fullPage: true });
    assert.deepEqual(failures, [], `Rate fixing: ${failures.join('; ')}`);
  } finally {
    await api.close();
    await context.close();
  }
}

/**
 * A partial redemption in both portals: the registry files it on an issued bond's corporate actions, the issuer sees
 * it and cannot withdraw it, and the registry rejects it again. Approval needs a second registry admin, which the
 * demo does not enrol; it and what settlement does to the nominal are covered by the backend tests.
 */
async function verifyPartialRedemption() {
  const failures = [];
  const day = (offsetDays) => new Date(Date.now() + offsetDays * 24 * 3600 * 1000).toISOString().slice(0, 10);
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const issuerContext = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const api = await apiSession(supportEmail);
  try {
    // A bond of its own: the demo's bonds are issued without terms, and terms are set before issuance.
    const assets = (await api.send('GET', '/api/v1/assets?size=200')).content;
    const demoBond = assets.find((a) => a.assetNumber === 'DEMO-BOND-MC-001');
    assert.ok(demoBond, 'The demo data needs its deployed ERC-20 bond');
    const asset = await api.send('POST', '/api/v1/assets', {
      issuerId: demoBond.issuerId, name: `Browser Redemption Bond ${Date.now()}`, tokenStandard: 'ERC20',
      chain: 'ETHEREUM', network: 'TESTNET', onchainLevel: 'SIMPLE', jurisdiction: 'DE_EWPG', currency: 'EUR',
      issueSize: 100000, denomination: 1000, issueDate: day(-180), maturityDate: day(1645),
    });
    await api.send('POST', `/api/v1/assets/${asset.id}/bond-terms`, {
      faceValue: 1000, currencyIso: 'EUR', issueDate: day(-180), maturityDate: day(1645), couponRate: 0.04,
      paymentFrequency: 'ANNUAL', dayCount: 'ACT_ACT_ICMA', callable: false,
    }, { Authorization: `Bearer ${await api.stepUp()}` });
    await api.send('POST', `/api/v1/assets/${asset.id}/submit`, {});
    await api.send('POST', `/api/v1/assets/${asset.id}/approve`, {});
    let deployment = await api.send('POST', `/api/v1/assets/${asset.id}/deploy`, { chain: 'ETHEREUM', network: 'TESTNET' });
    for (let wait = 0; wait < 40 && deployment.deploymentStatus === 'PENDING'; wait++) {
      await new Promise((resolve) => setTimeout(resolve, 3_000));
      deployment = await api.send('GET', `/api/v1/assets/${asset.id}/deployments/${deployment.id}`);
    }
    assert.equal(deployment.deploymentStatus, 'CONFIRMED', 'The token must deploy on the demo chain');
    await api.send('POST', `/api/v1/assets/${asset.id}/issue`, {});

    await page.goto(new URL('/login', operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('input[formcontrolname="email"]').fill(supportEmail);
    await page.locator('input[formcontrolname="password"]').fill(supportPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Operator');
    await waitForDashboard(page, 'Operator', failures);
    await settle(page);
    monitor(page, new URL(operatorUrl).origin, failures);
    await page.goto(new URL(`/assets/${asset.id}`, operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.getByRole('tab', { name: 'Corporate Actions' }).click();
    await page.getByRole('button', { name: 'Partial redemption' }).click();
    const form = page.locator('app-partial-redemption-dialog');
    await form.locator('mat-form-field').first().click();
    await page.getByRole('option').first().click();
    await form.getByLabel('Amount per unit (EUR)').fill('250');
    await page.waitForTimeout(600);
    await assertVisualFoundation(page, 'operator partial redemption dialog');
    await page.screenshot({ path: `${screenshotDir}/operator-partial-redemption.png` });
    await form.getByRole('button', { name: 'Propose' }).click();
    const stepUp = page.locator('app-step-up-dialog');
    await stepUp.getByLabel('Your TOTP code (6 digits)').fill(await unusedTotp(supportEmail, supportTotpSecret));
    const answered = page.waitForResponse((r) => r.url().endsWith('/corporate-actions/partial-redemptions')
      && r.request().method() === 'POST');
    await stepUp.getByRole('button', { name: /Verify & Confirm/ }).click();
    const answer = await answered;
    assert.equal(answer.status(), 201, `Proposing answered HTTP ${answer.status()}: ${await answer.text()}`);
    const proposed = page.locator('.ca-row', { hasText: 'PARTIAL REDEMPTION' });
    await proposed.getByRole('button', { name: 'Approve' }).waitFor({ state: 'visible' });
    await page.waitForTimeout(600);
    await page.screenshot({ path: `${screenshotDir}/operator-partial-redemption-proposed.png`, fullPage: true });

    const issuer = await issuerContext.newPage();
    await issuer.goto(new URL('/login', customerUrl).href, { waitUntil: 'domcontentloaded' });
    await issuer.locator('#email').fill(issuerEmail);
    await issuer.locator('#password').fill(issuerPassword);
    await submitLogin(issuer, issuer.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Issuer');
    await waitForDashboard(issuer, 'Issuer', failures);
    await settle(issuer);
    monitor(issuer, new URL(customerUrl).origin, failures);
    await visit(issuer, customerUrl, `/issuances/${asset.id}`, 'Bond Terms');
    const row = issuer.locator('tr', { hasText: /partial redemption/i }).first();
    await row.waitFor({ state: 'visible' });
    assert.equal(await row.getByRole('button', { name: 'Withdraw' }).count(), 0,
      'The issuer cannot withdraw the registry’s proposal');
    await row.scrollIntoViewIfNeeded();
    await issuer.waitForTimeout(600);
    await issuer.screenshot({ path: `${screenshotDir}/customer-partial-redemption.png`, fullPage: true });

    page.once('dialog', (prompt) => prompt.accept('Browser check'));
    await proposed.getByRole('button', { name: 'Reject' }).click();
    await stepUp.getByLabel('Your TOTP code (6 digits)').fill(await unusedTotp(supportEmail, supportTotpSecret));
    const rejected = page.waitForResponse((r) => r.url().endsWith('/reject-proposal'));
    await stepUp.getByRole('button', { name: /Verify & Confirm/ }).click();
    assert.equal((await rejected).status(), 200, 'Rejecting the proposal must succeed');
    await proposed.getByText('Rejected — propose again').waitFor({ state: 'visible' });
    assert.deepEqual(failures, [], `Partial redemption: ${failures.join('; ')}`);
  } catch (error) {
    await page.screenshot({ path: `${screenshotDir}/partial-redemption-failure.png`, fullPage: true });
    console.error(failures.join('\n'));
    throw error;
  } finally {
    await api.close();
    await context.close();
    await issuerContext.close();
  }
}

/** Asset screens whose fields must match the API: the edit form, the vault wizard and the audit log. */
async function verifyAssetScreens() {
  const failures = [];
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  const api = await apiSession(supportEmail);
  try {
    const listed = await api.send('GET', '/api/v1/assets?size=100');
    // The demo issuer's own deployed ERC-20, so that the KYC part below can sign in as that company.
    const underlying = (listed.content ?? listed).find((a) => a.assetNumber === 'DEMO-BOND-MC-001');
    assert.ok(underlying, 'The demo data needs its deployed ERC-20 bond');
    const vault = await api.send('POST', '/api/v1/assets', {
      name: `Browser vault ${Date.now()}`, issuerId: underlying.issuerId, tokenStandard: 'ERC4626',
      onchainLevel: 'SIMPLE', chain: 'ETHEREUM', network: 'TESTNET',
    });

    await page.goto(new URL('/login', operatorUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('input[formcontrolname="email"]').fill(supportEmail);
    await page.locator('input[formcontrolname="password"]').fill(supportPassword);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Operator');
    await waitForDashboard(page, 'Operator', failures);
    await settle(page);
    monitor(page, new URL(operatorUrl).origin, failures);

    // An asset without a currency used to be refused, because the form sent "".
    await page.goto(new URL(`/assets/${vault.id}/edit`, operatorUrl).href, { waitUntil: 'domcontentloaded' });
    const renamed = `${vault.name} (renamed)`;
    await page.locator('input[formcontrolname="name"]').fill(renamed);
    const [saved] = await Promise.all([
      page.waitForResponse((r) => r.url().endsWith(`/api/v1/assets/${vault.id}`) && r.request().method() === 'PUT'),
      page.getByRole('button', { name: 'Save Changes' }).click(),
    ]);
    assert.equal(saved.status(), 200, `Saving the asset answered HTTP ${saved.status()}: ${await saved.text()}`);
    await page.getByText(renamed).first().waitFor({ state: 'visible' });

    await page.getByRole('tab', { name: 'Deployments' }).click();
    await page.getByRole('link', { name: 'Deploy vault' }).click();
    // The whole field, not the select inside it: the empty select's label lies on top of it.
    await page.locator('mat-form-field').filter({ hasText: 'Underlying asset' }).locator('.mat-mdc-text-field-wrapper').click();
    await page.getByRole('option', { name: new RegExp(underlying.assetNumber) }).click();
    await page.getByRole('button', { name: 'Review' }).click();
    await page.waitForTimeout(600); // the step slides in
    await assertVisualFoundation(page, 'operator vault wizard');
    await page.screenshot({ path: `${screenshotDir}/operator-vault-wizard.png`, fullPage: true });
    const [deployed] = await Promise.all([
      page.waitForResponse((r) => r.url().endsWith(`/api/v1/assets/${vault.id}/deploy`)),
      page.getByRole('button', { name: 'Deploy vault' }).click(),
    ]);
    assert.equal(deployed.status(), 201, `Deploying the vault answered HTTP ${deployed.status()}: ${await deployed.text()}`);
    let deployment;
    for (let attempt = 0; attempt < 60; attempt++) {
      [deployment] = await api.send('GET', `/api/v1/assets/${vault.id}/deployments`);
      if (deployment.contractAddress || deployment.deploymentStatus === 'FAILED') break;
      await page.waitForTimeout(1000);
    }
    assert.notEqual(deployment.deploymentStatus, 'FAILED', 'The local chain refused the vault');
    assert.ok(deployment.contractAddress, 'The vault got no contract address');

    await page.goto(new URL('/audit', operatorUrl).href, { waitUntil: 'domcontentloaded' });
    const payloads = page.locator('.metadata-cell').filter({ hasText: '{' });
    await payloads.first().waitFor({ state: 'visible' });
    await assertVisualFoundation(page, 'operator audit log');
    await page.screenshot({ path: `${screenshotDir}/operator-audit-log.png`, fullPage: true });

    // A KYC document keeps its jurisdiction on both sides. A company deletes its own uploads, not the registry's.
    const customerContext = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
    try {
      const portal = await customerContext.newPage();
      await portal.goto(new URL('/login', customerUrl).href, { waitUntil: 'domcontentloaded' });
      await portal.locator('#email').fill(issuerEmail);
      await portal.locator('#password').fill(issuerPassword);
      await submitLogin(portal, portal.locator('button[type="submit"]'), '/api/v1/public/auth/login', 'Issuer');
      await waitForDashboard(portal, 'Issuer', failures);
      await settle(portal);
      monitor(portal, new URL(customerUrl).origin, failures);
      const fileName = `browser-register-extract-${Date.now()}.pdf`;
      await api.upload(`/api/v1/entities/${underlying.issuerId}/kyc/documents`, {
        file: { name: fileName, mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4\n%%EOF\n') },
        documentType: 'OTHER', jurisdiction: 'DE_EWPG',
      });

      await page.goto(new URL(`/customers/${underlying.issuerId}`, operatorUrl).href, { waitUntil: 'domcontentloaded' });
      await page.getByRole('tab', { name: 'KYC Documents' }).click();
      await page.getByRole('row').filter({ hasText: fileName }).getByText('DE_EWPG').waitFor({ state: 'visible' });

      await portal.goto(new URL('/kyc', customerUrl).href, { waitUntil: 'domcontentloaded' });
      await portal.getByRole('tab', { name: 'All Documents' }).click();
      const row = portal.getByRole('row').filter({ hasText: fileName });
      await row.getByText('DE_EWPG').waitFor({ state: 'visible' });
      assert.equal(await row.getByRole('button').count(), 1, 'A document the registry added can only be downloaded');
      await portal.waitForTimeout(600); // the tab slides in
      await assertVisualFoundation(portal, 'customer KYC documents');
      await portal.screenshot({ path: `${screenshotDir}/customer-kyc-documents.png`, fullPage: true });

      const own = `browser-own-upload-${Date.now()}.pdf`;
      await portal.getByRole('tab', { name: /Germany/ }).click();
      const form = portal.locator('#upload-DE_EWPG');
      // The floating label covers an empty select, so the field is clicked, as a person would.
      await form.locator('mat-form-field').filter({ hasText: 'Document Type' }).locator('.mat-mdc-text-field-wrapper').click();
      await portal.getByRole('option', { name: 'Other', exact: true }).click();
      await form.locator('input[type="file"]').setInputFiles(
        { name: own, mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4\n%%EOF\n') });
      await form.getByRole('button', { name: /Upload/ }).click();
      await portal.getByText('Document uploaded. Awaiting review.').waitFor({ state: 'visible' });
      await portal.getByRole('tab', { name: 'All Documents' }).click();
      await portal.getByRole('button', { name: `Delete ${own}` }).click();
      await portal.getByRole('dialog').getByRole('button', { name: 'Delete' }).click();
      await portal.getByText('Document deleted.').waitFor({ state: 'visible' });
      await portal.getByRole('row').filter({ hasText: own }).waitFor({ state: 'detached' });
    } finally {
      await customerContext.close();
    }
    assert.deepEqual(failures, [], `Asset screens: ${failures.join('; ')}`);
  } finally {
    await api.close();
    await context.close();
  }
}

/** Runs after the other journeys: by then the stack has written audit records of most kinds. */
// ── all-screens: every screen of both portals, for every role that may open it (screens.mjs) ───────────────────

/** The demo accounts that screens.mjs names in `as`; `visitor` is not signed in. */
const screenAccounts = {
  admin: [operatorEmail, operatorPassword],
  compliance: [approverEmail, supportPassword],
  audit: ['audit@registerwerk-demo.internal', supportPassword],
  relationship: ['relationship.manager@registerwerk-demo.internal', supportPassword],
  issuer: [issuerEmail, issuerPassword],
  trader: ['anna.schreiber@musterhafen-capital.example', supportPassword],
  investor: [customerEmail, customerPassword],
  companyAdmin: ['stefan.koch@nirgendbank-invest.example', supportPassword],
  publisher: ['dapps@musterhafen-capital.example', supportPassword],
  operator: [supportEmail, supportPassword],
};

/** The record each screen with a parameter is opened with: a named demo record, or else the first one there is,
 *  created if the demo has none. */
async function screenRecords() {
  const sessions = new Map();
  const as = async (account) => {
    if (!sessions.has(account)) sessions.set(account, await apiSession(screenAccounts[account][0]));
    return sessions.get(account);
  };
  const list = async (account, path) => {
    const body = await (await as(account)).send('GET', path);
    return body.content ?? body;
  };
  const first = async (account, path, pick = () => true) => {
    const items = await list(account, path);
    const item = items.find(pick) ?? items[0];
    assert.ok(item, `all-screens needs a record at ${path} (as ${account})`);
    return item;
  };
  /** The first record at `path`, after `create` if there is none yet. */
  const ensure = async (account, path, create) => {
    if (!(await list(account, path)).length) await create(await as(account));
    return first(account, path);
  };
  try {
    // The dual-control administrator: the operator account that may read and create all of these.
    const entity = await first('operator', '/api/v1/entities', (e) => e.entityNumber === 'DEMO-MC-001');
    // The listing order is not fixed, so sorted: a run must open the same pages as the one before it.
    const assets = (await list('operator', '/api/v1/assets?size=200'))
      .sort((a, b) => a.assetNumber.localeCompare(b.assetNumber));
    const assetOf = (standard) => (assets.find((a) => standard.test(a.tokenStandard)) ?? assets[0]).id;
    const screeningRuns = `/api/v1/compliance/screening/entities/${entity.id}/runs`;
    return {
      entity: entity.id,
      // A deployed asset with issuer control: its page has the most to show.
      asset: assetOf(/^ERC3643$/),
      bondAsset: assetOf(/3525|BOND/),
      vaultAsset: assetOf(/4626|7540/),
      screeningRun: (await ensure('operator', screeningRuns, (session) =>
        session.send('POST', `/api/v1/compliance/screening/entities/${entity.id}/screen`))).id,
      accessReview: (await ensure('operator', '/api/v1/access-reviews', (session) =>
        session.send('POST', '/api/v1/access-reviews', { name: 'Browser suite review' }))).id,
      organization: (await first('operator', '/api/v1/org-identity/orgs')).id,
      permission: (await first('operator', '/api/v1/permissions')).id,
      dappVersion: (await first('operator', '/api/v1/marketplace/admin/listings', (l) => l.currentVersionId)).currentVersionId,
      wallet: (await first('operator', '/api/v1/admin/wallets')).id,
      myTicket: (await ensure('companyAdmin', '/api/v1/me/support-tickets', (session) =>
        session.send('POST', '/api/v1/me/support-tickets',
          { subject: 'Browser suite question', description: 'Raised so that the ticket screens have one.', category: 'OTHER' }))).id,
      supportTicket: (await first('operator', '/api/v1/admin/support-tickets')).id,
      holding: (await first('investor', '/api/v1/investments')).id,
      issuance: (await first('issuer', '/api/v1/assets', (a) => a.assetNumber === 'DEMO-BOND-MC-001')).id,
      dapp: (await first('investor', '/api/v1/marketplace/catalog')).slug,
      listing: (await first('publisher', '/api/v1/marketplace/my-listings')).id,
      badToken: 'not-a-real-token',
    };
  } finally {
    for (const session of sessions.values()) await session.close();
  }
}

async function signIn(page, portal, account) {
  const [email, password] = screenAccounts[account];
  const operator = portal === 'operator';
  await page.goto(new URL('/login', operator ? operatorUrl : customerUrl).href, { waitUntil: 'domcontentloaded' });
  await page.locator(operator ? 'input[formcontrolname="email"]' : '#email').fill(email);
  await page.locator(operator ? 'input[formcontrolname="password"]' : '#password').fill(password);
  await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', account);
  await page.waitForFunction(() => location.pathname !== '/login', undefined, { timeout: 30_000 });
  await settle(page);
}

// The gateway in front of the customer portal allows a number of requests per minute and says how many are left.
const gateway = { remaining: Infinity, resetAt: 0 };
function watchGatewayQuota(page) {
  page.on('response', (response) => {
    const remaining = response.headers()['ratelimit-remaining'];
    if (remaining === undefined) return;
    gateway.remaining = Number(remaining);
    gateway.resetAt = Date.now() + Number(response.headers()['ratelimit-reset']) * 1000;
  });
}
async function waitForGatewayQuota() {
  if (gateway.remaining > 60) return;
  await new Promise((resolve) => setTimeout(resolve, Math.max(0, gateway.resetAt - Date.now()) + 1000));
  gateway.remaining = Infinity;
}

/** Opens one screen and returns what is wrong with it, if anything. */
async function checkScreen(page, baseUrl, screen, path, failures, signedIn) {
  failures.length = 0;
  const problems = [];
  try {
    await page.goto(new URL(path, baseUrl).href, { waitUntil: 'domcontentloaded' });
    await settle(page);
    const landed = new URL(page.url()).pathname;
    if (landed !== path) problems.push(`opened ${landed} instead`);
    // The screen's own area, so that a menu entry with the same words does not count.
    const main = page.locator('#main-content');
    const area = (await main.count()) ? main : page.locator('app-root');
    await area.getByText(screen.shows, { exact: false }).filter({ visible: true }).first()
      .waitFor({ state: 'visible', timeout: 10_000 })
      .catch(() => problems.push(`does not show "${screen.shows}"`));
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    if (overflow > 1) problems.push(`is ${overflow}px wider than the window`);
  } catch (error) {
    problems.push(error.message.split('\n')[0]);
  }
  // Without a session the portal's question who is signed in is answered with 401.
  const expected = signedIn ? screen.status ?? [] : [401, ...screen.status ?? []];
  return [...problems, ...failures.filter((f) =>
    !expected.some((status) => f.startsWith(`HTTP ${status}:`) || f.includes(`status of ${status}`)))];
}

async function verifyAllScreens() {
  const records = await screenRecords();
  const problems = [];
  let visits = 0;
  for (const [portal, baseUrl] of [['operator', operatorUrl], ['customer', customerUrl]]) {
    const wanted = screens[portal].filter((screen) => !screen.skip);
    const photographed = new Set();
    for (const account of new Set(wanted.flatMap((screen) => screen.as))) {
      const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
      const page = await context.newPage();
      const failures = [];
      try {
        watchGatewayQuota(page);
        const signedIn = account !== 'visitor';
        if (signedIn) await signIn(page, portal, account);
        // From here on: before signing in the portal asks who is signed in, and is told nobody.
        monitor(page, new URL(baseUrl).origin, failures);
        for (const screen of wanted.filter((s) => s.as.includes(account))) {
          const path = screen.record ? screen.route.replace(/:\w+/, records[screen.record]) : screen.route;
          await waitForGatewayQuota();
          const found = await checkScreen(page, baseUrl, screen, path, failures, signedIn);
          visits++;
          const picture = `${screenshotDir}/screen-${portal}${screen.route.replaceAll(/[/:]+/g, '-')}`;
          if (found.length) {
            problems.push(`${portal} ${screen.route} as ${account}: ${[...new Set(found)].join('; ')}`);
            await page.screenshot({ path: `${picture}-${account}-FAILED.png`, fullPage: true });
          } else if (!photographed.has(screen.route)) {
            photographed.add(screen.route);
            await page.screenshot({ path: `${picture}.png`, fullPage: true });
          }
        }
      } finally {
        await context.close();
      }
    }
  }
  assert.deepEqual(problems, [], `screens with problems (${problems.length}):\n${problems.join('\n')}`);
  console.log(`all-screens: ${visits} visits, no problems`);
}

/**
 * Delivery versus payment between two companies, each signing with its own wallet on the demo chain: a listing for
 * stablecoin, the buyer pays into the settlement contract, the seller delivers and is paid. A second trade then runs
 * out of time and its buyer takes the payment back; for that the demo chain's clock is moved past the deadline.
 */
async function verifyDvpTrade() {
  const bond = 'Musterhafen Green Bond 2024';
  const seller = { email: customerEmail, password: customerPassword, wallet: demoWallet };
  // Fantasia: a company the demo gates let trade (Abendmuster has a screening hit, Rheinmuster a legal block).
  const buyer = {
    email: 'sandra.richter@fantasia-fonds.example', password: supportPassword,
    wallet: '0x15d34AAf54267DB7D7c367839AAf71A00a2C6A65',
  };
  // A price of its own, so that the rows of this run can be told from those of an earlier one.
  const price = 100 + (Math.floor(Date.now() / 1000) % 900) / 100 + 0.01;
  const money = (value) => value.toFixed(2);
  const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
  const rpc = async (method, params = []) => {
    const response = await fetch(anvilUrl, {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ jsonrpc: '2.0', id: 1, method, params }),
    });
    const body = await response.json();
    assert.ok(!body.error, `${method}: ${body.error?.message}`);
    return body.result;
  };
  const balance = async (token, owner) => BigInt(await rpc('eth_call',
    [{ to: token, data: `0x70a08231${owner.slice(2).toLowerCase().padStart(64, '0')}` }, 'latest']));

  const open = async (party) => {
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
    await injectWallet(context, party.wallet);
    const page = await context.newPage();
    const failures = [];
    await page.goto(new URL('/login', customerUrl).href, { waitUntil: 'domcontentloaded' });
    await page.locator('#email').fill(party.email);
    await page.locator('#password').fill(party.password);
    await submitLogin(page, page.locator('button[type="submit"]'), '/api/v1/public/auth/login', party.email);
    await waitForDashboard(page, party.email, failures);
    await settle(page);
    monitor(page, new URL(customerUrl).origin, failures);
    return { context, page, failures };
  };
  // Clicked on the field: the label of an empty select lies over the middle of the select itself.
  const choose = async (page, field, option) => {
    await page.locator('mat-form-field', { hasText: field }).click();
    await page.getByRole('option', { name: option }).click();
  };
  const tab = async (page, name) => {
    await visit(page, customerUrl, '/trading', 'Trading');
    await page.getByRole('tab', { name }).click();
  };
  const sign = async (page, total, rowButton, dialogButton, screenshot) => {
    await tab(page, 'History');
    await page.locator('tr', { hasText: bond }).filter({ hasText: money(total) }).first()
      .getByRole('button', { name: rowButton }).click();
    const dialog = page.locator('mat-dialog-container');
    await dialog.getByRole('button', { name: dialogButton }).waitFor({ state: 'visible' });
    await assertVisualFoundation(page, `settlement dialog (${dialogButton})`);
    await page.waitForTimeout(600); // the dialog fades in
    await page.screenshot({ path: `${screenshotDir}/customer-${screenshot}.png` });
    await dialog.getByRole('button', { name: dialogButton }).click();
    await dialog.getByText('Sent and mined').waitFor({ state: 'visible', timeout: 60_000 });
    await dialog.getByRole('button', { name: 'Close' }).click();
  };

  const sessions = [];
  const parties = [];
  try {
    const buyerApi = await apiSession(buyer.email);
    sessions.push(buyerApi);
    const reaches = async (total, status) => {
      let trade;
      for (let wait = 0; wait < 60; wait++) {
        trade = (await buyerApi.send('GET', '/api/v1/trading/history'))
          .find((entry) => Math.abs(Number(entry.totalPrice) - total) < 0.001);
        if (trade?.settlementStatus === status) return trade;
        await sleep(3_000);
      }
      assert.fail(`The trade over ${money(total)} must become ${status}, it is ${trade?.settlementStatus}`);
    };
    const selling = await open(seller);
    parties.push(selling);
    const buying = await open(buyer);
    parties.push(buying);

    await tab(selling.page, 'Sell');
    await choose(selling.page, 'Held asset', new RegExp(bond));
    await selling.page.getByLabel('Quantity').fill('10');
    await selling.page.getByLabel('Price per unit').fill(money(price));
    await selling.page.getByRole('switch', { name: 'Use company default payment option' }).click();
    await choose(selling.page, 'Accepted payment options', 'Stablecoin');
    await selling.page.keyboard.press('Escape');
    await choose(selling.page, 'Stablecoin payment rail', /AUEUR/);
    await selling.page.getByRole('button', { name: 'Create listing' }).click();
    await selling.page.getByText('Sell listing created.').waitFor({ state: 'visible' });

    const buy = async (quantity) => {
      await tab(buying.page, 'Marketplace');
      await buying.page.locator('tr', { hasText: bond }).filter({ hasText: money(price) }).first()
        .getByRole('button', { name: 'Buy' }).click();
      await buying.page.getByLabel('Quantity').fill(String(quantity));
      await choose(buying.page, 'Payment option', 'Stablecoin');
      await choose(buying.page, 'Settlement wallet source', 'Bound wallet (address book)');
      await buying.page.locator('mat-form-field', { hasText: 'Bound wallet (address book)' })
        .getByRole('button').click();
      const picker = buying.page.locator('mat-dialog-container');
      await picker.getByRole('tab', { name: 'Custom address' }).click();
      await picker.getByPlaceholder('0x…').fill(buyer.wallet);
      await picker.getByRole('button', { name: 'Use this address' }).click();
      await buying.page.getByRole('button', { name: 'Submit buy order' }).click();
      await buying.page.getByText('Order placed. Pay in from your wallet under History.').waitFor({ state: 'visible' });
    };

    await buy(5);
    const first = await reaches(5 * price, 'PENDING');
    const terms = await buyerApi.send('POST', `/api/v1/trading/history/${first.id}/dvp`, {});
    const unitsBefore = await balance(terms.assetToken, buyer.wallet);
    const cashBefore = await balance(terms.paymentToken, seller.wallet);
    await sign(buying.page, 5 * price, 'Pay in', 'Pay in', 'dvp-pay-in');
    await reaches(5 * price, 'PAYMENT_LOCKED');
    await sign(selling.page, 5 * price, 'Deliver', 'Deliver and get paid', 'dvp-deliver');
    await reaches(5 * price, 'SETTLED');
    assert.equal(await balance(terms.assetToken, buyer.wallet) - unitsBefore, 5n, 'The buyer must receive the units');
    assert.equal(await balance(terms.paymentToken, seller.wallet) - cashBefore, BigInt(terms.paymentAmount),
      'The seller must be paid in the same settlement');
    await tab(buying.page, 'History');
    await buying.page.getByRole('button', { name: 'Confirmation' }).first().waitFor({ state: 'visible' });
    await buying.page.waitForTimeout(600); // the tab slides in
    await assertVisualFoundation(buying.page, 'trade history');
    await buying.page.screenshot({ path: `${screenshotDir}/customer-dvp-settled.png`, fullPage: true });

    await buy(2);
    const second = await reaches(2 * price, 'PENDING');
    const lateTerms = await buyerApi.send('POST', `/api/v1/trading/history/${second.id}/dvp`, {});
    const cashOfBuyer = await balance(lateTerms.paymentToken, buyer.wallet);
    await sign(buying.page, 2 * price, 'Pay in', 'Pay in', 'dvp-pay-in-late');
    await reaches(2 * price, 'PAYMENT_LOCKED');
    await rpc('evm_increaseTime', [73 * 3600]);
    await rpc('evm_mine');
    await sign(buying.page, 2 * price, 'Settlement details', 'Take the payment back', 'dvp-take-back');
    await reaches(2 * price, 'CANCELLED');
    assert.equal(await balance(lateTerms.paymentToken, buyer.wallet), cashOfBuyer, 'The buyer must have the money back');

    for (const party of parties) assert.deepEqual(party.failures, [], `delivery versus payment:\n${party.failures.join('\n')}`);
  } catch (error) {
    for (const [index, party] of parties.entries()) {
      await party.page.screenshot({ path: `${screenshotDir}/dvp-failure-${index}.png`, fullPage: true }).catch(() => {});
      console.error(`delivery versus payment, party ${index}: ${party.failures.join('; ')}`);
    }
    throw error;
  } finally {
    for (const party of parties) await party.context.close();
    for (const session of sessions) await session.close();
  }
}

async function verifyAuditChain() {
  const session = await apiSession(supportEmail);
  try {
    const result = await session.send('POST', '/api/v1/audit/chain/verify');
    assert.equal(result.status, 'VALID',
      `The audit chain must verify: broken at record ${result.firstBrokenSequenceNo} (${result.reason})`);
  } finally {
    await session.close();
  }
}

try {
  if (!only || only === 'customer') await verifyCustomer();
  if (!only || only === 'issuer') await verifyIssuer();
  if (!only || only === 'operator') await verifyOperator();
  if (!only || only === 'impersonation') await verifyImpersonation();
  if (!only || only === 'wallets') await verifyWallets();
  if (!only || only === 'chain-crypto') await verifyChainCrypto();
  // Last: with KEY_MIGRATION_EXECUTE=1 it moves units to another wallet.
  if (!only || only === 'holder-blocks') await verifyHolderBlocks();
  if (!only || only === 'connections') await verifyConnections();
  if (!only || only === 'identity-request') await verifyIdentityRequest();
  if (!only || only === 'offerings') await verifyOfferings();
  if (!only || only === 'statements') await verifyStatements();
  if (!only || only === 'step-up-actions') await verifyStepUpActions();
  if (!only || only === 'rate-fixing') await verifyRateFixing();
  if (!only || only === 'partial-redemption') await verifyPartialRedemption();
  if (!only || only === 'asset-screens') await verifyAssetScreens();
  if (!only || only === 'all-screens') await verifyAllScreens();
  if (!only || only === 'key-migration') await verifyKeyMigration();
  if (!only || only === 'dvp-trade') await verifyDvpTrade();
  if (!only || only === 'audit-chain') await verifyAuditChain();
  console.log(`Headless Chromium checks passed (${only ?? 'customer, issuer, operator, impersonation, wallets, chain-crypto, holder-blocks, connections, identity-request, offerings, statements, step-up-actions, rate-fixing, asset-screens, all-screens, key-migration, dvp-trade, audit-chain'}). Screenshots: ${screenshotDir}`);
} finally {
  await browser.close();
}

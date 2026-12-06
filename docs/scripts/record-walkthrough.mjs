// Records the README and docs walkthrough: one issuance from the issuer's draft to the investors' positions,
// across the customer and the operator portal, in headless Chromium against the running demo stack.
//
// Run it on a freshly seeded stack (`docker compose down -v && docker compose up -d --build` with a copy of
// .env.example.test), then render the media with scripts/render-walkthrough.sh:
//
//   cd docs && npm run record:walkthrough && ./scripts/render-walkthrough.sh
//
// Each scene is a clip of its own. Sign-ins and waits for the chain happen between scenes, off camera.
// The run fails on page errors, console errors and failed same-origin requests.
import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
import { mkdir, rm, writeFile } from 'node:fs/promises';
import { chromium } from 'playwright';

const customerUrl = process.env.CUSTOMER_BASE_URL ?? 'http://localhost:44201';
const operatorUrl = process.env.OPERATOR_BASE_URL ?? 'http://localhost:44200';
const workDir = process.env.WALKTHROUGH_DIR ?? '/tmp/registerwerk-walkthrough';
const size = { width: 1440, height: 900 };
// How long a viewer gets to read a screen. Set WALKTHROUGH_PACE=0 for a fast dry run.
const pace = Number(process.env.WALKTHROUGH_PACE ?? '1');

const ISSUANCE_NAME = 'Musterhafen Green Bond 2031';
const DEMO_PASSWORD = 'demo1234!';
// DemoDataSeeder.DEMO_TOTP_SECRET: the authenticator of the demo's operator accounts.
const DEMO_TOTP_SECRET = 'JBSWY3DPEHPK3PXP';

const personas = {
  issuer: {
    portal: customerUrl, email: 'heinz.weber@musterhafen-capital.example',
    label: 'Issuer', who: 'Musterhafen Capital · customer portal', colour: '#0D9488',
  },
  operator: {
    portal: operatorUrl, email: 'dual-control.admin@registerwerk-demo.internal',
    label: 'Registrar', who: 'registry staff · operator portal', colour: '#B45309',
  },
  approver: {
    portal: operatorUrl, email: 'compliance.officer@registerwerk-demo.internal',
    label: 'Second approver', who: 'compliance officer · operator portal', colour: '#BE123C',
  },
  investorA: {
    portal: customerUrl, email: 'maria.braun@nirgendbank-invest.example',
    label: 'Investor A', who: 'Nirgendbank Invest · customer portal', colour: '#4F46E5', company: 'Nirgendbank Invest AG',
    // Anvil development accounts 1 and 4: the wallets the demo binds for these two companies.
    wallet: process.env.WALKTHROUGH_WALLET_A ?? '0x70997970C51812dc3A010C7d01b50e0d17dc79C8', request: 6000, allot: 6000,
  },
  investorB: {
    portal: customerUrl, email: 'sandra.richter@fantasia-fonds.example',
    label: 'Investor B', who: 'Fantasia Digital Fonds · customer portal', colour: '#7C3AED', company: 'Fantasia Digital Fonds AG',
    wallet: process.env.WALKTHROUGH_WALLET_B ?? '0x15d34AAf54267DB7D7c367839AAf71A00a2C6A65', request: 6000, allot: 4000,
  },
};

const failures = [];
const clips = [];
let browser;

const pause = (ms) => new Promise((done) => setTimeout(done, ms * pace));
const sleep = (ms) => new Promise((done) => setTimeout(done, ms));

function totpAt(step) {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  const bits = [...DEMO_TOTP_SECRET].map((c) => alphabet.indexOf(c).toString(2).padStart(5, '0')).join('');
  const key = Buffer.from(bits.match(/.{8}/g).map((b) => Number.parseInt(b, 2)));
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(step));
  const h = createHmac('sha1', key).update(counter).digest();
  const o = h[19] & 15;
  return String((((h[o] & 0x7f) << 24) | (h[o + 1] << 16) | (h[o + 2] << 8) | h[o + 3]) % 1_000_000).padStart(6, '0');
}

// The backend accepts each account's code once, and codes one time step early. Returns an unused one, waiting if needed.
const lastTotpStep = new Map();
async function nextTotp(persona) {
  const now = () => Math.floor(Date.now() / 30_000);
  const step = Math.max(now(), (lastTotpStep.get(persona.email) ?? 0) + 1);
  while (step > now() + 1) await sleep(1000);
  lastTotpStep.set(persona.email, step);
  return totpAt(step);
}

/** Caption and pointer drawn into the page, because a headless recording shows neither. */
function overlay({ label, who, colour, text }) {
  const draw = () => {
    if (document.getElementById('rw-walkthrough')) return;
    const root = document.createElement('div');
    root.id = 'rw-walkthrough';
    root.innerHTML = `
      <style>
        #rw-walkthrough * { box-sizing: border-box; pointer-events: none; }
        #rw-caption { position: fixed; left: 50%; bottom: 18px; transform: translateX(-50%); z-index: 2147483646;
          display: flex; align-items: center; gap: 12px; max-width: 92vw; padding: 10px 18px 10px 10px;
          border-radius: 999px; background: rgba(10, 14, 28, .93); color: #fff; white-space: nowrap;
          font: 500 16px/1.3 Manrope, system-ui, sans-serif; box-shadow: 0 10px 30px rgba(0,0,0,.35); }
        #rw-caption b { padding: 5px 12px; border-radius: 999px; background: ${colour}; font-weight: 700; }
        #rw-caption small { color: #9CA3AF; font-size: 13px; }
        #rw-pointer { position: fixed; left: -40px; top: -40px; width: 22px; height: 22px; margin: -11px 0 0 -11px;
          z-index: 2147483647; border-radius: 50%; background: rgba(245, 158, 11, .45); border: 2px solid #F59E0B;
          transition: transform .12s; }
        #rw-pointer.down { transform: scale(1.9); background: rgba(245, 158, 11, .25); }
      </style>
      <div id="rw-caption"><b></b><span></span><small></small></div>
      <div id="rw-pointer"></div>`;
    document.documentElement.appendChild(root);
    root.querySelector('b').textContent = label;
    root.querySelector('span').textContent = text;
    root.querySelector('small').textContent = who;
    const pointer = root.querySelector('#rw-pointer');
    addEventListener('mousemove', (e) => { pointer.style.left = `${e.clientX}px`; pointer.style.top = `${e.clientY}px`; }, true);
    addEventListener('mousedown', () => pointer.classList.add('down'), true);
    addEventListener('mouseup', () => setTimeout(() => pointer.classList.remove('down'), 140), true);
  };
  if (document.readyState === 'loading') addEventListener('DOMContentLoaded', draw);
  else draw();
}

function monitor(page, origin, where) {
  page.on('pageerror', (error) => failures.push(`${where}: page: ${error.message}`));
  page.on('console', (message) => {
    if (message.type() === 'error') failures.push(`${where}: console: ${message.text()}`);
  });
  page.on('response', (response) => {
    if (response.url().startsWith(origin) && response.status() >= 400) {
      failures.push(`${where}: HTTP ${response.status()}: ${response.url()}`);
    }
  });
}

async function settle(page) {
  await page.waitForLoadState('domcontentloaded');
  await page.waitForLoadState('networkidle', { timeout: 15_000 }).catch(() => {});
  await page.locator('app-root').waitFor({ state: 'visible' });
  await page.evaluate(() => document.fonts.ready);
}

async function signIn(persona) {
  const context = await browser.newContext({ viewport: size });
  const page = await context.newPage();
  await page.goto(new URL('/login', persona.portal).href);
  const operator = persona.portal === operatorUrl;
  await page.locator(operator ? 'input[formcontrolname="email"]' : '#email').fill(persona.email);
  await page.locator(operator ? 'input[formcontrolname="password"]' : '#password').fill(DEMO_PASSWORD);
  await page.locator('button[type="submit"]').click();
  await page.waitForFunction(() => location.pathname === '/dashboard', undefined, { timeout: 30_000 });
  await settle(page);
  persona.session = await context.storageState();
  await context.close();
}

/** An authenticated GET outside the recording, used to wait for the chain and to find the new ids. */
async function api(persona, path) {
  const context = await browser.newContext({ storageState: persona.session });
  try {
    const response = await context.request.get(new URL(path, persona.portal).href);
    assert.ok(response.ok(), `GET ${path} as ${persona.label}: HTTP ${response.status()} ${await response.text()}`);
    return await response.json();
  } finally {
    await context.close();
  }
}

async function until(what, probe, timeoutMs = 240_000) {
  const deadline = Date.now() + timeoutMs;
  let last;
  while (Date.now() < deadline) {
    last = await probe();
    if (last.done) return last.value;
    await sleep(3000);
  }
  throw new Error(`Timed out waiting for ${what}; last seen: ${JSON.stringify(last?.seen)}`);
}

/** Pointer movement, typing and selects at a speed a viewer can follow. */
function actor(page) {
  const click = async (locator) => {
    await locator.waitFor({ state: 'visible' });
    await locator.scrollIntoViewIfNeeded();
    const box = await locator.boundingBox();
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2, { steps: pace ? 22 : 1 });
    await pause(220);
    await locator.click();
    await pause(260);
  };
  return {
    click,
    type: async (locator, text) => {
      // Click the Material form field, as a user does: its floating label lies over an empty input.
      await locator.waitFor({ state: 'visible' }); // count() below does not wait
      const field = locator.locator('xpath=ancestor::mat-form-field[1]');
      await click((await field.count()) ? field : locator);
      await locator.pressSequentially(String(text), { delay: pace ? 28 : 0 });
      await pause(160);
    },
    choose: async (select, option) => {
      await click(select);
      await click(page.getByRole('option', { name: option }));
    },
    tab: async (name) => click(page.getByRole('tab', { name })),
    scroll: async (locator) => {
      await locator.evaluate((el) => el.scrollIntoView({ behavior: 'smooth', block: 'center' }));
      await pause(900);
    },
  };
}

/**
 * A signed-in page of `persona` on `path` that can be recorded in clips while it stays open (a dialog waiting for
 * a second approver, for example). `record(text, play)` records one clip; `play(page, act, shot)` performs it, and
 * `shot(name)` saves a screenshot without the caption and pointer.
 */
async function openStage(persona, path) {
  const context = await browser.newContext({ viewport: size, storageState: persona.session });
  await context.addInitScript(overlay, { label: persona.label, who: persona.who, colour: persona.colour, text: '' });
  const page = await context.newPage();
  monitor(page, new URL(persona.portal).origin, `${persona.label} on ${path}`);
  await page.goto(new URL(path, persona.portal).href, { waitUntil: 'domcontentloaded' });
  await settle(page);
  assert.ok(!new URL(page.url()).pathname.startsWith('/login'), `${persona.label} on ${path}: not signed in`);
  const act = actor(page);
  const caption = (text) => page.evaluate((value) => {
    const target = document.querySelector('#rw-caption span');
    if (target) target.textContent = value;
  }, text);
  const shot = async (name) => {
    // Real time, whatever the pace: tab changes, floating labels and dialogs must have finished animating.
    await page.waitForTimeout(900);
    await page.locator('#rw-walkthrough').evaluate((el) => { el.style.display = 'none'; });
    await page.screenshot({ path: `${workDir}/screenshots/${name}.png` });
    await page.locator('#rw-walkthrough').evaluate((el) => { el.style.display = ''; });
  };
  const record = async (text, play) => {
    const number = String(clips.length + 1).padStart(2, '0');
    const clip = `clip-${number}.webm`;
    try {
      await caption(text);
      await page.screencast.start({ path: `${workDir}/${clip}`, size, quality: 90 });
      await pause(1400);
      await play(page, act, shot);
      await pause(1800);
      await page.screencast.stop();
      clips.push(clip);
      console.log(`scene ${number} recorded: ${persona.label} — ${text}`);
    } catch (error) {
      await page.screenshot({ path: `${workDir}/failure-${number}.png`, fullPage: true }).catch(() => {});
      throw new Error(`scene ${number} (${persona.label}: ${text}) failed at ${page.url()}`, { cause: error });
    }
  };
  return { page, act, record, close: () => context.close() };
}

/** Records one clip as `persona` on `path`. */
async function scene(persona, text, path, play) {
  const stage = await openStage(persona, path);
  try {
    await stage.record(text, play);
  } finally {
    await stage.close();
  }
}

/** Fills the operator's open step-up dialog with `persona`'s next one-time code and confirms it. */
async function confirmDialog(page, act, persona) {
  const dialog = page.locator('app-step-up-dialog');
  await act.type(dialog.getByLabel('Your TOTP code (6 digits)'), await nextTotp(persona));
  await act.click(dialog.locator('mat-dialog-actions button').last());
  await dialog.waitFor({ state: 'detached' });
}

/** The second approver decides the open request in their Approvals inbox with their own code. */
async function approveInInbox(page, act, persona, shot) {
  await act.click(page.getByRole('button', { name: 'Approve', exact: true }).first());
  await act.type(page.getByLabel('Your authenticator code'), await nextTotp(persona));
  if (shot) await shot('08-approver-inbox');
  await act.click(page.getByRole('button', { name: 'Confirm approval' }));
  await page.getByText('No requests are waiting for your approval.').waitFor({ state: 'visible' });
}

const orderRow = (page, investor) =>
  page.locator('app-subscription-orders .so-row').filter({ hasText: new RegExp(investor.wallet, 'i') });
const iconButton = (row, icon) => row.locator('button').filter({ has: row.page().locator('mat-icon', { hasText: icon }) });

async function placeOrder(persona, assetId, shotName) {
  await scene(persona, `Subscribes for ${persona.request.toLocaleString('en-GB')} units`, '/investments/orders',
    async (page, act, shot) => {
      await act.type(page.getByLabel('Asset ID'), assetId);
      await act.type(page.getByLabel('Wallet address'), persona.wallet);
      await act.type(page.getByLabel('Requested amount'), persona.request);
      await act.click(page.getByRole('button', { name: 'Submit Order' }));
      await page.getByRole('row').filter({ hasText: assetId }).first().waitFor({ state: 'visible' });
      await pause(900);
      if (shotName) await shot(shotName);
    });
}

async function main() {
  await rm(workDir, { recursive: true, force: true });
  await mkdir(`${workDir}/screenshots`, { recursive: true });
  await writeFile(`${workDir}/term-sheet.md`, [
    `# ${ISSUANCE_NAME} — term sheet (fictitious demo document)`, '',
    '- Issuer: Musterhafen Capital AG (fictitious)', '- Issue size: 10,000 units of EUR 1',
    '- Maturity: 15 December 2031', '- This document is demo data and offers nothing to anyone.', '',
  ].join('\n'));

  browser = await chromium.launch(process.env.CHROMIUM_PATH ? { executablePath: process.env.CHROMIUM_PATH } : {});
  const { issuer, operator, approver, investorA, investorB } = personas;
  for (const persona of Object.values(personas)) await signIn(persona);

  let assetId;
  await scene(issuer, 'Drafts a new bond', '/issuances/new', async (page, act, shot) => {
    await act.type(page.getByLabel('Issuance Name'), ISSUANCE_NAME);
    await act.choose(page.locator('mat-select[formcontrolname="jurisdiction"]'), 'Germany — eWpG / BaFin');
    await act.scroll(page.getByLabel('Denomination'));
    await act.type(page.getByLabel('Currency'), 'EUR');
    await act.type(page.getByLabel('Issue Size'), '10000');
    // One unit is one euro: the portals show a holder's unit count next to the currency, and the issue size is
    // checked against allocated units, so only then do all screens agree (docs/platform/known-limitations.md).
    await act.type(page.getByLabel('Denomination'), '1');
    await page.getByLabel('Issue Date').fill('2026-12-15');
    await page.getByLabel('Maturity Date').fill('2031-12-15');
    await page.locator('input[type="file"]').setInputFiles(`${workDir}/term-sheet.md`);
    await act.scroll(page.getByText('term-sheet.md'));
    await shot('01-issuer-draft');
    await act.click(page.getByRole('button', { name: 'Next' }).first());
    await act.click(page.locator('mat-select[formcontrolname="tokenStandard"]'));
    await pause(900);
    await act.click(page.getByRole('option', { name: 'ERC-20', exact: true }));
    await act.click(page.getByRole('button', { name: 'Next' }).last());
    await pause(1500);
    await act.click(page.getByRole('button', { name: 'Create Issuance' }));
    await page.waitForURL(/\/issuances\/[0-9a-f-]{36}$/);
    assetId = page.url().split('/').pop();
    await settle(page);
    await act.click(page.getByRole('button', { name: 'Submit for Approval' }));
    await page.getByText(/pending approval/i).first().waitFor({ state: 'visible' });
  });

  await scene(operator, 'Reviews the issuance and approves it', `/assets/${assetId}`, async (page, act, shot) => {
    await pause(1500);
    await shot('02-registrar-review');
    await act.click(page.getByRole('button', { name: 'Approve', exact: true }));
    await page.getByRole('button', { name: 'Issue', exact: true }).waitFor({ state: 'visible' });
  });

  await scene(issuer, 'Deploys the token to the chain (the demo’s local Sepolia devnet)', `/issuances/${assetId}`,
    async (page, act) => {
      await act.click(page.getByRole('button', { name: 'Deploy to Chain' }));
      await pause(2000);
    });

  await until('the deployment to be confirmed', async () => {
    const found = await api(operator, `/api/v1/assets/${assetId}/deployments`);
    const list = Array.isArray(found) ? found : found.content;
    const states = list.map((d) => d.deploymentStatus);
    assert.ok(!states.includes('FAILED'), `deployment failed: ${JSON.stringify(list)}`);
    return { done: states.includes('CONFIRMED'), value: list, seen: states };
  });

  await scene(operator, 'Sees the confirmed deployment and opens the issuance', `/assets/${assetId}`,
    async (page, act, shot) => {
      await act.tab('Deployments');
      await page.getByRole('tabpanel').getByText('CONFIRMED', { exact: true }).first().waitFor({ state: 'visible' });
      await pause(1200);
      await shot('03-registrar-deployment');
      await act.click(page.getByRole('button', { name: 'Issue', exact: true }));
      await page.getByRole('button', { name: 'Suspend' }).waitFor({ state: 'visible' });
    });

  await placeOrder(investorA, assetId, '04-investor-order');
  await placeOrder(investorB, assetId);

  await scene(operator, 'Allocates the oversubscribed bond: B is scaled down', `/assets/${assetId}`,
    async (page, act, shot) => {
      await act.tab('Subscription Orders');
      for (const investor of [investorA, investorB]) {
        await act.click(iconButton(orderRow(page, investor), 'check_circle'));
        const dialog = page.getByRole('dialog');
        await dialog.getByLabel('Allocated amount').fill('');
        await act.type(dialog.getByLabel('Allocated amount'), investor.allot);
        await act.click(dialog.getByRole('button', { name: 'Allocate' }));
        await orderRow(page, investor).getByText('ALLOCATED', { exact: true }).waitFor({ state: 'visible' });
      }
      await shot('05-registrar-allocation');
    });

  for (const investor of [investorA, investorB]) {
    await scene(investor, 'Accepts the allocation and gets the payment instructions', '/investments/orders',
      async (page, act, shot) => {
        await act.click(page.getByRole('button', { name: /Accept allocation/ }));
        await page.getByText('Payment due').first().waitFor({ state: 'visible' });
        await pause(900);
        if (investor === investorA) await shot('06-investor-payment');
      });
  }

  // Confirms one payment and files the settlement for a second approver; the dialog stays open, waiting.
  const confirmAndRequestSettlement = async (page, act, investor, shot) => {
    await act.click(iconButton(orderRow(page, investor), 'payments'));
    const dialog = page.getByRole('dialog').filter({ hasText: 'Amount received' });
    await dialog.getByLabel('Amount received').fill('');
    await act.type(dialog.getByLabel('Amount received'), investor.allot);
    await act.click(dialog.getByRole('button', { name: 'Confirm payment' }));
    await confirmDialog(page, act, operator);
    await orderRow(page, investor).getByText('PAID', { exact: true }).waitFor({ state: 'visible' });
    await act.click(iconButton(orderRow(page, investor), 'verified'));
    await act.click(page.locator('app-step-up-dialog').getByRole('button', { name: 'Request approval' }));
    await page.locator('app-step-up-dialog').getByText('Waiting for a second approver').waitFor({ state: 'visible' });
    if (shot) {
      await pause(700);
      await shot('07-registrar-four-eyes');
    }
  };

  // With the approval in hand, the registrar confirms with their own code; the mint is submitted.
  const finishSettlement = async (page, act, investor) => {
    await page.locator('app-step-up-dialog').getByText('Approved', { exact: false }).first()
      .waitFor({ state: 'visible', timeout: 60_000 });
    await confirmDialog(page, act, operator);
    await orderRow(page, investor).getByText(/MINT PENDING|SETTLED/).waitFor({ state: 'visible' });
  };

  const settlement = await openStage(operator, `/assets/${assetId}`);
  await settlement.record('Confirms the payment and asks a second approver to settle', async (page, act, shot) => {
    await act.tab('Subscription Orders');
    await confirmAndRequestSettlement(page, act, investorA, shot);
  });
  await scene(approver, 'Checks the exact request and approves it with their own code', '/approvals',
    async (page, act, shot) => approveInInbox(page, act, approver, shot));
  await settlement.record('Confirms with their own code: one transaction whitelists the wallet and mints',
    async (page, act) => {
      await finishSettlement(page, act, investorA);
      await pause(1500);
    });
  await settlement.close();

  // The second investor goes through the same dialogs off camera.
  {
    const registrar = await openStage(operator, `/assets/${assetId}`);
    await registrar.act.tab('Subscription Orders');
    await confirmAndRequestSettlement(registrar.page, registrar.act, investorB);
    const inbox = await openStage(approver, '/approvals');
    await approveInInbox(inbox.page, inbox.act, approver);
    await inbox.close();
    await finishSettlement(registrar.page, registrar.act, investorB);
    await registrar.close();
  }

  await until('both orders to be settled (mint final and indexed)', async () => {
    const found = await api(operator, `/api/v1/assets/${assetId}/orders?size=50`);
    const list = Array.isArray(found) ? found : found.content;
    const states = list.map((o) => o.status);
    assert.ok(!states.includes('SETTLEMENT_FAILED'),
      `settlement failed: ${list.map((o) => o.settlementFailureReason).filter(Boolean).join('; ')}`);
    return { done: states.length === 2 && states.every((s) => s === 'SETTLED'), value: list, seen: states };
  }, 420_000);

  // The holder sync credits the register from the indexed mints.
  await until('both investors to be credited in the register', async () => {
    const found = await api(operator, `/api/v1/assets/${assetId}/holders?size=50`);
    const rows = Array.isArray(found) ? found : found.content;
    const units = (investor) => Number(rows.find(
      (row) => row.walletAddress?.toLowerCase() === investor.wallet.toLowerCase())?.nominalAmount ?? 0);
    const seen = [units(investorA), units(investorB)];
    return { done: seen[0] === investorA.allot && seen[1] === investorB.allot, value: rows, seen };
  }, 420_000);

  await scene(investorA, 'Holds the position once the mint is final', '/investments', async (page, act, shot) => {
    const row = page.getByText(ISSUANCE_NAME).first();
    await row.waitFor({ state: 'visible' });
    await pause(1200);
    await shot('09-investor-position');
    await act.click(row);
    await settle(page);
    await pause(1800);
  });

  await scene(issuer, 'Sees both investors in the register', `/issuances/${assetId}`, async (page, act, shot) => {
    const register = page.locator('mat-card').filter({ has: page.getByText(/^\s*Holders \(2\)/) });
    for (const investor of [investorA, investorB]) {
      // The portal names a wallet by its company; the units must be the allotted ones.
      await register.getByRole('row').filter({ hasText: investor.company })
        .filter({ hasText: investor.allot.toLocaleString('en-US') }).waitFor();
    }
    await act.scroll(register);
    // The screenshot must show the register itself, whether or not the smooth scroll has finished.
    await register.evaluate((el) => el.scrollIntoView({ behavior: 'instant', block: 'center' }));
    await pause(1500);
    await shot('10-issuer-register');
  });

  await writeFile(`${workDir}/clips.txt`, `${clips.join('\n')}\n`);
  await browser.close();
  assert.deepEqual(failures, [], `Runtime failures during the walkthrough:\n${failures.join('\n')}`);
  console.log(`Recorded ${clips.length} scenes and the screenshots in ${workDir}`);
}

try {
  await main();
} finally {
  await browser?.close();
  if (failures.length) console.error(`Browser failures:\n${failures.join('\n')}`);
}

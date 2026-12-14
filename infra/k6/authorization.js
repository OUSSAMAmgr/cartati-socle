// Test de charge des autorisations (L17, CFL-49) : paiements POS de bout en bout Nginx → gateway → A → B → C,
// montée progressive jusqu'à K6_RATE autorisations/s (défaut 300), palier, puis descente.
//
//   k6 run infra/k6/authorization.js                 (k6 installé, stack sur http://127.0.0.1:8080)
//   infra/k6/run.sh                                  (k6 en conteneur + requête d'invariant sur le ledger)
//
// Critères (thresholds) : p95 des autorisations < K6_P95 ms (500), ≥ 99 % de paiements AUTORISEE, < 1 % d'échecs
// HTTP. Le « 0 double débit » se vérifie en base après le test (check-ledger.sh, lancé par run.sh).
//
// Variables (toutes facultatives sauf le mot de passe admin) :
//   BASE_URL            http://127.0.0.1:8080 (Nginx)
//   ADMIN_PHONE         0600000000 · ADMIN_PASSWORD : mot de passe ACTUEL de l'administrateur
//   K6_RATE             débit cible en autorisations/s (300)      K6_START_RATE  débit initial (10)
//   K6_RAMP             durée de la montée (1m)                   K6_HOLD        durée du palier (3m)
//   K6_AMOUNT           montant de chaque paiement en centimes (100)
//   K6_DUP_RATIO        part des paiements envoyés DEUX FOIS en même temps, même transactionId (0.05)
//   K6_MERCHANTS        commerçants (défaut : 1 pour 50 req/s ; la gateway limite à 100 req/s par utilisateur)
//   K6_HOLDERS          porteurs, un compte chacun (20)
//   K6_CARDS            cartes (défaut : K6_RATE × 4, soit 15 paiements par carte et par minute au palier :
//                       l'anti-fraude du switch refuse au-delà de 20 par minute)
//   K6_P95              seuil du p95 en ms (500)
// Le jeton d'accès vit 15 min : préparation + test doivent tenir dans ce délai.
import http from 'k6/http';
import exec from 'k6/execution';
import { check } from 'k6';
import { Counter, Rate } from 'k6/metrics';
import { BASE_URL, call, createCards, createMerchants, login, uuid, warmup } from './lib.js';

const RATE = parseInt(__ENV.K6_RATE || '300', 10);
const START_RATE = parseInt(__ENV.K6_START_RATE || '10', 10);
const RAMP = __ENV.K6_RAMP || '1m';
const HOLD = __ENV.K6_HOLD || '3m';
const AMOUNT = parseInt(__ENV.K6_AMOUNT || '100', 10);
const DUP_RATIO = parseFloat(__ENV.K6_DUP_RATIO || '0.05');
const MERCHANTS = parseInt(__ENV.K6_MERCHANTS || String(Math.max(2, Math.ceil(RATE / 50))), 10);
const HOLDERS = parseInt(__ENV.K6_HOLDERS || '20', 10);
const CARDS = parseInt(__ENV.K6_CARDS || String(Math.max(40, RATE * 4)), 10);
const P95 = parseInt(__ENV.K6_P95 || '500', 10);

const authorized = new Counter('payments_authorized');
const pending = new Counter('payments_pending');
const refused = new Counter('payments_refused');
const paymentOk = new Rate('payment_ok');
const duplicateMismatch = new Counter('duplicate_mismatch');

export const options = {
  setupTimeout: '10m',
  scenarios: {
    authorizations: {
      executor: 'ramping-arrival-rate',
      startRate: START_RATE,
      timeUnit: '1s',
      preAllocatedVUs: Math.max(50, RATE),
      maxVUs: Math.max(200, RATE * 4),
      stages: [
        { target: RATE, duration: RAMP },
        { target: RATE, duration: HOLD },
        { target: 0, duration: '20s' },
      ],
    },
  },
  thresholds: {
    'http_req_duration{name:authorize}': [`p(95)<${P95}`],
    'http_req_failed{name:authorize}': ['rate<0.01'],
    payment_ok: ['rate>0.99'],
    duplicate_mismatch: ['count==0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const adminPhone = __ENV.ADMIN_PHONE || '0600000000';
  const adminPassword = __ENV.ADMIN_PASSWORD;
  if (!adminPassword) throw new Error('ADMIN_PASSWORD non défini (mot de passe actuel de l\'administrateur)');
  const runId = uuid().slice(0, 8);
  console.log(`RUN_ID=${runId} cible=${RATE}/s commerçants=${MERCHANTS} porteurs=${HOLDERS} cartes=${CARDS}`);

  const admin = login(adminPhone, adminPassword);
  warmup(admin, ['/api/users/me', '/api/acquirer/merchants/me', '/api/issuer/cardholders/me',
    `/api/switch/transactions/${uuid()}`]);
  const merchants = createMerchants(admin, MERCHANTS, runId);
  // Chaque compte finance sa part du test (plus une marge) : un refus SOLDE_INSUFFISANT fausserait la mesure
  const seconds = 60 * 6;
  const deposit = Math.ceil((RATE * seconds * AMOUNT * 1.5) / HOLDERS);
  const { cards } = createCards(admin, HOLDERS, CARDS, deposit, runId);

  // Préchauffage A → B → C (JVM, pools, clients HTTP) : quelques paiements acceptés avant de mesurer
  for (let i = 0; i < 5; i++) {
    const c = cards[cards.length - 1 - i];
    const tx = uuid();
    call('POST', '/api/acquirer/payments', paymentBody(tx, merchants[0].id, c), merchants[0].token, 201,
      { 'Idempotency-Key': tx });
  }
  console.log(`RUN_ID=${runId} préparation terminée`);
  return { runId, merchants, cards };
}

function paymentBody(tx, merchantId, card) {
  return {
    transactionId: tx, merchantId, amount: AMOUNT, currency: 'MAD', channel: 'POS',
    card: { pan: card.pan, expiryMonth: card.month, expiryYear: card.year, cvv: card.cvv },
    orderReference: `K6-${tx.slice(0, 8)}`,
  };
}

function record(res) {
  let status = '';
  let code = '';
  try {
    status = res.json('status') || '';
    code = res.json('refusalCode') || '';
  } catch (e) { /* corps non JSON (502, 504 de Nginx...) */ }
  if (status === 'AUTORISEE') authorized.add(1);
  else if (status === 'EN_ATTENTE') pending.add(1);
  else if (status === 'REFUSEE') refused.add(1, { code });
  paymentOk.add(res.status === 201 && status === 'AUTORISEE');
  return status;
}

export default function (data) {
  const i = exec.scenario.iterationInTest;
  // Tourniquet : chaque carte revient à intervalle régulier (vélocité de l'anti-fraude respectée)
  const card = data.cards[i % data.cards.length];
  const merchant = data.merchants[i % data.merchants.length];
  const tx = uuid();
  const params = {
    headers: {
      'Content-Type': 'application/json', Accept: 'application/json, application/problem+json',
      Authorization: `Bearer ${merchant.token}`, 'Idempotency-Key': tx,
    },
    tags: { name: 'authorize' },
    timeout: '20s',
  };
  const body = JSON.stringify(paymentBody(tx, merchant.id, card));

  if (Math.random() >= DUP_RATIO) {
    const res = http.post(`${BASE_URL}/api/acquirer/payments`, body, params);
    const status = record(res);
    check(res, { 'paiement 201 AUTORISEE': () => res.status === 201 && status === 'AUTORISEE' });
    return;
  }

  // Double envoi simultané (double clic, retry réseau) : un seul débit, une seule décision. On ne sait pas
  // laquelle des deux requêtes gagne : le perdant relit le paiement du gagnant, 201 (décision rejouée) ou 202
  // (gagnant encore en vol, EN_ATTENTE). La décision du paiement est donc celle de la réponse 201.
  // Tag distinct : ces paires ne comptent pas dans les seuils de latence des autorisations simples.
  const dupParams = Object.assign({}, params, { tags: { name: 'authorize_duplicate' } });
  const [first, second] = http.batch([
    ['POST', `${BASE_URL}/api/acquirer/payments`, body, dupParams],
    ['POST', `${BASE_URL}/api/acquirer/payments`, body, dupParams],
  ]);
  const statusOf = (r) => { try { return r.json('status') || ''; } catch (e) { return ''; } };
  const consistent = [201, 202].includes(first.status) && [201, 202].includes(second.status)
    && (first.status !== 201 || second.status !== 201 || statusOf(first) === statusOf(second));
  if (!consistent) duplicateMismatch.add(1);
  const decision = second.status === 201 && first.status !== 201 ? second : first;
  const status = record(decision);
  check(decision, { 'paiement 201 AUTORISEE': () => decision.status === 201 && status === 'AUTORISEE' });
  check(second, { 'doublon : même décision (ou EN_ATTENTE)': () => consistent });
}

export function teardown(data) {
  console.log(`RUN_ID=${data.runId} fin du test : vérifier le ledger (check-ledger.sh ${data.runId})`);
}

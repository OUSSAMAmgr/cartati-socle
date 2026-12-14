// Préparation des données d'un test de charge (k6) : commerçants (A), porteurs, comptes et cartes (C).
// Tout passe par Nginx et la gateway, comme un vrai client. Aucun PAN, CVV ou mot de passe n'est écrit
// dans la sortie : les cartes restent dans la mémoire de k6 (setup data).
import http from 'k6/http';
import crypto from 'k6/crypto';
import { sleep } from 'k6';

export const BASE_URL = __ENV.BASE_URL || 'http://127.0.0.1:8080';

const JSON_HEADERS = { 'Content-Type': 'application/json', Accept: 'application/json, application/problem+json' };

export function uuid() {
  const b = new Uint8Array(crypto.randomBytes(16));
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const h = Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

export function digits(n) {
  let s = '';
  for (let i = 0; i < n; i++) s += Math.floor(Math.random() * 10);
  return s;
}

export function headers(token, extra) {
  const h = Object.assign({}, JSON_HEADERS, extra || {});
  if (token) h.Authorization = `Bearer ${token}`;
  return { headers: h, tags: { name: 'setup' }, timeout: '30s' };
}

// Requête de préparation : rejouée sur 429 (limites de débit de la gateway) et sur 5xx/réseau (JVM froide).
// Les POST de préparation sont rejoués sans risque : un échec ici arrête le test (fail).
export function call(method, path, body, token, expected, extraHeaders) {
  for (let attempt = 1; attempt <= 8; attempt++) {
    const res = http.request(method, BASE_URL + path, body === undefined ? null : JSON.stringify(body),
      headers(token, extraHeaders));
    if (res.status === expected) return res;
    if (res.status !== 429 && res.status !== 0 && res.status < 500) {
      throw new Error(`${method} ${path} : HTTP ${res.status} (attendu ${expected}) ${res.body}`);
    }
    sleep(Math.min(attempt, 4));
  }
  throw new Error(`${method} ${path} : pas de réponse ${expected} après 8 essais`);
}

// Requêtes de préparation en parallèle (http.batch), par paquets, avec la même règle de rejeu.
export function callBatch(requests, chunk) {
  const out = [];
  for (let i = 0; i < requests.length; i += chunk) {
    let pending = requests.slice(i, i + chunk).map((r, k) => ({ r, k: i + k }));
    for (let attempt = 1; pending.length > 0; attempt++) {
      if (attempt > 8) throw new Error(`${pending.length} requêtes de préparation sans réponse après 8 essais`);
      const res = http.batch(pending.map(({ r }) => [r.method, BASE_URL + r.path, JSON.stringify(r.body),
        headers(r.token)]));
      const retry = [];
      res.forEach((x, j) => {
        const { r, k } = pending[j];
        if (x.status === r.expected) out[k] = x;
        else if (x.status === 429 || x.status === 0 || x.status >= 500) retry.push(pending[j]);
        else throw new Error(`${r.method} ${r.path} : HTTP ${x.status} (attendu ${r.expected}) ${x.body}`);
      });
      pending = retry;
      if (pending.length > 0) sleep(Math.min(attempt, 4));
    }
  }
  return out;
}

// GET répétés jusqu'à 4 réponses non 5xx d'affilée (donc sur chaque réplique de la gateway) : sur une stack
// fraîche, la première requête vers un service (JVM froide, JWKS, pools) peut dépasser le délai de Nginx.
export function warmup(token, paths) {
  for (const path of paths) {
    let ok = 0;
    for (let attempt = 1; ok < 4; attempt++) {
      if (attempt > 90) throw new Error(`${path} ne répond pas après 90 essais`);
      const res = http.get(BASE_URL + path, headers(token));
      if (res.status === 0 || res.status >= 500) { ok = 0; sleep(2); } else ok++;
    }
  }
}

export function login(phone, password) {
  const res = call('POST', '/api/auth/login', { phoneNumber: phone, password }, null, 200);
  if (res.json('passwordChangeRequired') !== false) {
    throw new Error(`le compte ${phone} doit changer son mot de passe provisoire avant le test`);
  }
  return res.json('accessToken');
}

// Utilisateur créé par l'admin ; connecté (mot de passe provisoire remplacé) seulement si withToken.
export function createUser(adminToken, role, runId, withToken) {
  // Un POST expiré a pu aboutir quand même : le rejeu répondrait 409 (téléphone déjà pris). Chaque essai
  // crée donc un utilisateur NEUF (autre téléphone) ; un éventuel orphelin sans porteur ni commerçant est sans effet.
  let res;
  let phone;
  for (let attempt = 1; ; attempt++) {
    phone = `06${digits(8)}`;
    res = http.post(`${BASE_URL}/api/users`, JSON.stringify({
      phoneNumber: phone, firstName: 'K6', lastName: `${role}-${runId}`, nationalId: `K6${digits(8)}`, role,
    }), headers(adminToken));
    if (res.status === 201) break;
    if (attempt >= 8 || (res.status !== 409 && res.status !== 429 && res.status !== 0 && res.status < 500)) {
      throw new Error(`POST /api/users : HTTP ${res.status} (attendu 201) ${res.body}`);
    }
    sleep(Math.min(attempt, 4));
  }
  const user = { id: res.json('user.id'), phone };
  if (!withToken) return user;
  const temp = res.json('temporaryPassword');
  const password = `K6-${digits(8)}-Mdp`;
  const first = call('POST', '/api/auth/login', { phoneNumber: phone, password: temp }, null, 200);
  const changed = http.post(`${BASE_URL}/api/auth/change-password`,
    JSON.stringify({ currentPassword: temp, newPassword: password }), headers(first.json('accessToken')));
  if (changed.status >= 300) throw new Error(`changement du mot de passe ${role} : HTTP ${changed.status}`);
  user.token = login(phone, password);
  return user;
}

// Commerçants : la gateway limite le débit par utilisateur (100 req/s par défaut) ; plusieurs commerçants
// répartissent la charge comme le feraient de vraies boutiques.
export function createMerchants(adminToken, count, runId) {
  const merchants = [];
  for (let i = 0; i < count; i++) {
    const user = createUser(adminToken, 'MERCHANT', runId, true);
    const res = call('POST', '/api/acquirer/merchants', {
      userId: user.id, name: `Charge k6 ${runId} #${i + 1}`, country: 'MA', categoryCode: '5411',
    }, adminToken, 201);
    merchants.push({ id: res.json('merchantId'), token: user.token });
  }
  return merchants;
}

// Porteurs (un compte chacun, crédité de `deposit` centimes) puis cartes réparties sur les comptes :
// plusieurs comptes évitent qu'une seule ligne `accounts` concentre tous les verrous.
export function createCards(adminToken, holders, cardCount, deposit, runId) {
  const accounts = [];
  for (let i = 0; i < holders; i++) {
    const user = createUser(adminToken, 'CLIENT', runId, false);
    const res = call('POST', '/api/issuer/cardholders', {
      userId: user.id, firstName: 'Porteur', lastName: `K6-${runId}`, phoneNumber: user.phone,
    }, adminToken, 201);
    accounts.push(res.json('accounts.0.id'));
  }
  callBatch(accounts.map((id) => ({
    method: 'POST', path: `/api/issuer/accounts/${id}/deposits`, body: { depositId: uuid(), amount: deposit },
    token: adminToken, expected: 201,
  })), 10);
  // Plafonds maximaux de la banque : seuls le solde et l'anti-fraude limitent la carte
  const issued = callBatch(Array.from({ length: cardCount }, (_, i) => ({
    method: 'POST', path: '/api/issuer/cards',
    body: { accountId: accounts[i % holders], dailyLimit: 2000000, monthlyLimit: 5000000 },
    token: adminToken, expected: 201,
  })), 10);
  return {
    accounts,
    cards: issued.map((r) => ({
      pan: r.json('pan'), cvv: r.json('cvv'), month: r.json('card.expiryMonth'), year: r.json('card.expiryYear'),
    })),
  };
}

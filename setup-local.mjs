import { spawn, spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { setTimeout as delay } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';

const root = fileURLToPath(new URL('./', import.meta.url));
const api = join(root, 'apps', 'api');
const configFile = join(root, '.env.native.json');
const jar = join(api, 'target', 'mercadinho-api-0.1.0-SNAPSHOT.jar');
const windows = process.platform === 'win32';

function run(command, args, options = {}) {
  const result = spawnSync(command, args, { cwd: root, stdio: 'inherit', ...options });
  if (result.error) throw result.error;
  if (result.status !== 0) throw new Error(`Falha em ${command} (código ${result.status}).`);
  return result.stdout;
}

function config() {
  return JSON.parse(readFileSync(configFile, 'utf8'));
}

function postgres(database, user, password) {
  return {
    ...process.env,
    PGHOST: '127.0.0.1',
    PGPORT: '5432',
    PGDATABASE: database,
    PGUSER: user,
    PGPASSWORD: password,
    PGCONNECT_TIMEOUT: '5',
  };
}

function prepareDatabase(settings) {
  const app = postgres('mercadinho', 'mercadinho', settings.DB_PASSWORD);
  const check = () => spawnSync('psql', ['-X', '-w', '-Atc', 'SHOW server_version_num'], {
    env: app, encoding: 'utf8',
  });
  let result = check();
  if (result.status !== 0) {
    if (!/^[a-f0-9]{64}$/.test(settings.DB_PASSWORD)) {
      throw new Error('Confira a senha do banco existente em .env.native.json.');
    }
    // O psql solicita a senha administrativa no terminal quando necessário.
    const sql = `
SELECT pg_advisory_lock(82147836);
SELECT 'CREATE ROLE mercadinho LOGIN PASSWORD ''${settings.DB_PASSWORD}'''
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'mercadinho')
\\gexec
SELECT 'CREATE DATABASE mercadinho OWNER mercadinho'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'mercadinho')
\\gexec
`;
    run('psql', ['-X', '-v', 'ON_ERROR_STOP=1', '-f', '-'], {
      env: postgres('postgres', process.env.MERCADINHO_PG_ADMIN || 'postgres', process.env.PGPASSWORD),
      input: sql,
      stdio: ['pipe', 'inherit', 'inherit'],
    });
    result = check();
  }
  if (result.status !== 0) {
    throw new Error('Confira a senha do usuário mercadinho em .env.native.json e o acesso ao banco local.');
  }
  if (Number(result.stdout.trim()) < 160000) throw new Error('Use PostgreSQL 16 ou superior.');
}

function buildApi() {
  run(windows ? 'mvnw.cmd' : './mvnw', ['-q', '-DskipTests', 'package'], {
    cwd: api, shell: windows,
  });
}

function startApi(settings, port) {
  return spawn('java', ['-jar', jar], {
    cwd: api, stdio: 'inherit', env: { ...process.env, SERVER_ADDRESS: '127.0.0.1', ...settings, PORT: String(port) },
  });
}

async function availablePort() {
  const server = createServer();
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      server.close(error => error ? reject(error) : resolve(port));
    });
  });
}

async function applyMigrations(settings) {
  const port = await availablePort();
  const child = startApi({ ...settings, SERVER_ADDRESS: '127.0.0.1' }, port);
  const stopped = new Promise(resolve => {
    child.once('error', resolve);
    child.once('exit', code => resolve(new Error(`A API encerrou com código ${code}.`)));
  });
  const deadline = Date.now() + 120_000;
  try {
    while (Date.now() < deadline) {
      const outcome = await Promise.race([stopped, delay(500)]);
      if (outcome) throw outcome;
      const response = await fetch(`http://127.0.0.1:${port}/api/v1/saude`, {
        signal: AbortSignal.timeout(1500),
      }).catch(() => null);
      if (response?.ok) {
        const health = await response.json();
        if (health.status === 'UP' && health.banco === 'UP') return;
      }
    }
    throw new Error('A API não ficou pronta em 120 segundos. Confira o log acima.');
  } finally {
    if (child.pid && child.exitCode === null && child.signalCode === null) child.kill();
    await stopped;
  }
}

async function main() {
  if (process.argv[2] === 'api') {
    const settings = config();
    buildApi();
    const child = startApi(settings, process.env.PORT || 8080);
    child.once('error', error => { console.error(error.message); process.exitCode = 1; });
    child.once('exit', code => { process.exitCode = code ?? 1; });
    return;
  }
  if (Number(process.versions.node.split('.')[0]) < 22) throw new Error('Use Node.js 22 ou superior.');
  const javaVersion = spawnSync('java', ['-version'], { encoding: 'utf8' });
  const javaMajor = Number(javaVersion.stderr?.match(/version "(\d+)/)?.[1]);
  if (!Number.isInteger(javaMajor) || javaMajor < 17) throw new Error('Use JDK 17 ou superior no PATH.');
  run('psql', ['--version']);

  if (!existsSync(configFile)) {
    writeFileSync(configFile, JSON.stringify({
      DB_URL: 'jdbc:postgresql://127.0.0.1:5432/mercadinho',
      DB_USER: 'mercadinho',
      DB_PASSWORD: randomBytes(32).toString('hex'),
      BOOTSTRAP_ADMIN_EMAIL: 'admin@mercadinho.local',
      BOOTSTRAP_ADMIN_SENHA: randomBytes(24).toString('base64url'),
    }, null, 2) + '\n', { flag: 'wx', mode: 0o600 });
  }
  const settings = config();
  if (settings.DB_USER !== 'mercadinho' || settings.DB_URL !== 'jdbc:postgresql://127.0.0.1:5432/mercadinho') {
    throw new Error('O setup provisiona somente o banco mercadinho local na porta 5432.');
  }

  prepareDatabase(settings);
  run('npm', ['ci'], { shell: windows });
  mkdirSync(join(api, 'certs'), { recursive: true });
  buildApi();
  await applyMigrations(settings);
  console.log(`
Instalação concluída. API e banco responderam ao teste de saúde.
Senha inicial do administrador: consulte BOOTSTRAP_ADMIN_SENHA em .env.native.json.

API:     npm run dev:server
Web/PWA: npm run dev:web
Desktop: npm run dev:electron
Mobile:  npm run dev:mobile
`);
}

main().catch(error => {
  console.error(error.message);
  process.exitCode = 1;
});

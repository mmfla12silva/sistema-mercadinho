import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, copyFileSync, writeFileSync, readFileSync, readdirSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('.', import.meta.url));
const api = join(root, 'apps', 'api');
const desktop = join(root, 'apps', 'desktop');
const staging = join(desktop, 'dist', 'installer-local');
const release = join(desktop, 'release', 'local');

function run(command, args, cwd = root, shell = false) {
  execFileSync(command, args, { cwd, shell, stdio: 'inherit' });
}

function build() {
  if (process.platform !== 'win32' || process.arch !== 'x64') {
    throw new Error('Gere o instalador em um Windows x64, com Node.js x64 e JDK x64.');
  }
  const jdk = process.env.JAVA_HOME;
  if (!jdk || !existsSync(join(jdk, 'jmods')) || !existsSync(join(jdk, 'bin', 'jlink.exe'))) {
    throw new Error('Aponte JAVA_HOME para um JDK completo, com jlink e jmods.');
  }

  run('mvnw.cmd', ['-q', '-DskipTests', 'package'], api, true);
  const target = join(api, 'target');
  const jars = readdirSync(target).filter(nome => /^mercadinho-api-.*\.jar$/.test(nome));
  if (jars.length !== 1) throw new Error('Execute mvnw.cmd clean e tente novamente. É necessário um único JAR da API.');

  run('npm.cmd', ['run', 'build', '-w', '@mercadinho/web'], root, true);
  run('npm.cmd', ['run', 'build', '-w', '@mercadinho/desktop'], root, true);
  rmSync(staging, { recursive: true, force: true });
  mkdirSync(staging, { recursive: true });
  copyFileSync(join(target, jars[0]), join(staging, 'mercadinho-api.jar'));
  run(join(jdk, 'bin', 'jlink.exe'), [
    '--add-modules', 'java.se,jdk.crypto.ec,jdk.unsupported,jdk.zipfs,jdk.management',
    '--strip-debug', '--no-header-files', '--no-man-pages', '--output', join(staging, 'java'),
  ]);

  const desktopPackage = JSON.parse(readFileSync(join(desktop, 'package.json'), 'utf8'));
  const config = {
    ...desktopPackage.build,
    directories: { output: 'release/local' },
    files: [...desktopPackage.build.files, '!dist/installer-local/**'],
    extraResources: [...desktopPackage.build.extraResources,
      { from: 'dist/installer-local', to: 'api-local', filter: ['java/**/*', 'mercadinho-api.jar'] }],
    artifactName: 'Sistema-Mercadinho-Local-${version}-${arch}.${ext}',
  };
  const configPath = join(staging, 'electron-builder.json');
  writeFileSync(configPath, JSON.stringify(config));
  mkdirSync(release, { recursive: true });
  const installer = join(release, `Sistema-Mercadinho-Local-${desktopPackage.version}-x64.exe`);
  rmSync(installer, { force: true });
  run('npm.cmd', ['exec', '-w', '@mercadinho/desktop', '--', 'electron-builder',
    '--config', 'dist/installer-local/electron-builder.json', '--win', '--x64', '--publish', 'never'], root, true);
  if (!existsSync(installer)) throw new Error('O instalador esperado não foi encontrado.');
  console.log(`Instalador: ${installer}`);
}

try {
  build();
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}

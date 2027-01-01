// Buduje www/: index.html + lokalny Tailwind + lokalne fonty (działa offline).
import { execSync } from 'node:child_process';
import { transformSync } from 'esbuild';
import { mkdirSync, readdirSync, copyFileSync, readFileSync, writeFileSync, existsSync, rmSync } from 'node:fs';

rmSync('www', { recursive: true, force: true });
mkdirSync('www/fonts', { recursive: true });
// Starsze WebView (tablety ze starym Androidem) nie znają nowszej składni JS/CSS,
// więc skrypt i style przepuszczamy przez esbuild z niskim targetem.
const TARGET = ['chrome53'];
let html = readFileSync('src/index.html', 'utf8');
const scripts = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)];
const main = scripts[scripts.length - 1];
const js = transformSync(main[1], { target: TARGET, minify: false, charset: 'utf8' }).code;
writeFileSync('www/app.js', js);
html = html.replace(main[0], '<script src="app.js"></script>');
html = html.replace(/<style>([\s\S]*?)<\/style>/, (_, css) => `<style>${transformSync(css, { loader: 'css', target: TARGET }).code}</style>`);
writeFileSync('www/index.html', html);
if (existsSync('src/media')) { mkdirSync('www/media', { recursive: true }); for (const f of readdirSync('src/media')) copyFileSync('src/media/' + f, 'www/media/' + f); }
writeFileSync('www/version.json', JSON.stringify({ sha: process.env.GITHUB_SHA || '', time: new Date().toISOString() }));

execSync('npx tailwindcss -c tailwind.config.js -i src/input.css -o www/tailwind.css --minify', { stdio: 'inherit' });
writeFileSync('www/tailwind.css', transformSync(readFileSync('www/tailwind.css', 'utf8'), { loader: 'css', target: TARGET, minify: true }).code);

const families = [
  ['inter', [300, 400, 500, 600, 700, 800]],
  ['jetbrains-mono', [500, 700, 800]],
];
let css = '';
let copied = 0;
for (const [pkg, weights] of families) {
  for (const subset of ['latin', 'latin-ext']) {
    for (const w of weights) {
      const f = `node_modules/@fontsource/${pkg}/${subset}-${w}.css`;
      if (!existsSync(f)) { console.warn('brak', f); continue; }
      let c = readFileSync(f, 'utf8');
      c = c.replace(/,\s*url\([^)]*\.woff\)\s*format\(['"]woff['"]\)/g, '');
      c = c.replace(/url\(\.\/files\/([^)]+\.woff2)\)/g, (_, name) => {
        copyFileSync(`node_modules/@fontsource/${pkg}/files/${name}`, `www/fonts/${name}`);
        copied++;
        return `url(./fonts/${name})`;
      });
      css += c + '\n';
    }
  }
}
writeFileSync('www/fonts.css', css);
console.log(`OK: www/ gotowe, fontów: ${copied}`);

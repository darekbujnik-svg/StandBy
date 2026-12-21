// Buduje www/: index.html + lokalny Tailwind + lokalne fonty (działa offline).
import { execSync } from 'node:child_process';
import { mkdirSync, copyFileSync, readFileSync, writeFileSync, existsSync, rmSync } from 'node:fs';

rmSync('www', { recursive: true, force: true });
mkdirSync('www/fonts', { recursive: true });
copyFileSync('src/index.html', 'www/index.html');

execSync('npx tailwindcss -c tailwind.config.js -i src/input.css -o www/tailwind.css --minify', { stdio: 'inherit' });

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

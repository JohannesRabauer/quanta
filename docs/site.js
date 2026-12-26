document.documentElement.classList.add('js');
const calm = matchMedia('(prefers-reduced-motion: reduce)');

// --- The lantern: the light starts at the flame, falls on one letter and follows the pointer; the owl looks where it goes ---
const hero = document.getElementById('hero');
const scene = hero.querySelector('.scene');
const flame = document.getElementById('flame');
const firstLetter = scene.querySelector('.lit article:nth-child(4)');
const pupils = hero.querySelector('.pupils');
let light = null;
let target = null;
let frame = 0;

const middle = (element) => {
  const f = element.getBoundingClientRect();
  const s = scene.getBoundingClientRect();
  return { x: f.left + f.width / 2 - s.left, y: f.top + f.height / 2 - s.top };
};
const draw = () => {
  scene.style.setProperty('--x', `${light.x}px`);
  scene.style.setProperty('--y', `${light.y}px`);
  const eye = pupils.getBoundingClientRect();
  const s = scene.getBoundingClientRect();
  const dx = light.x + s.left - (eye.left + eye.width / 2);
  const dy = light.y + s.top - (eye.top + eye.height / 2);
  const far = Math.max(Math.hypot(dx, dy), 60);
  pupils.setAttribute('transform', `translate(${(dx / far) * 5.5} ${(dy / far) * 5.5})`);
};
const step = () => {
  const dx = target.x - light.x;
  const dy = target.y - light.y;
  const ease = calm.matches ? 1 : 0.14;
  light = { x: light.x + dx * ease, y: light.y + dy * ease };
  draw();
  frame = Math.hypot(dx, dy) > 0.5 ? requestAnimationFrame(step) : 0;
};
const moveTo = (p) => { target = p; if (!frame) frame = requestAnimationFrame(step); };
const follow = (e) => {
  const s = scene.getBoundingClientRect();
  moveTo({ x: e.clientX - s.left, y: e.clientY - s.top });
};
light = target = middle(calm.matches ? firstLetter : flame);
draw();
if (!calm.matches) setTimeout(() => { if (target === light) moveTo(middle(firstLetter)); }, 1300);
hero.addEventListener('pointermove', follow, { passive: true });
hero.addEventListener('pointerdown', follow, { passive: true });
hero.addEventListener('pointerleave', (e) => { if (e.pointerType === 'mouse') moveTo(middle(firstLetter)); });
addEventListener('resize', () => { light = target = middle(firstLetter); draw(); });

// --- The letter ---
const marks = document.querySelectorAll('.mark');
const show = (mark) => marks.forEach((m) => {
  m.setAttribute('aria-pressed', String(m === mark));
  document.getElementById(`note-${m.dataset.note}`).hidden = m !== mark;
});
marks.forEach((mark) => {
  mark.addEventListener('click', () => show(mark));
  // spans instead of buttons, because only they break across lines like a marker stroke
  mark.addEventListener('keydown', (e) => {
    if (e.key !== 'Enter' && e.key !== ' ') return;
    e.preventDefault();
    show(mark);
  });
});

// --- Dragging through the year ---
const slider = document.getElementById('day');
const contracts = [...document.querySelectorAll('#contracts li')].map((li) => ({
  li, state: li.querySelector('.state'), by: Date.parse(li.dataset.by), cost: Number(li.dataset.cost), text: li.querySelector('.state').textContent,
}));
const DAY = 86400000;
const euro = new Intl.NumberFormat('en-GB', { style: 'currency', currency: 'EUR' });
const longDay = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'long', year: 'numeric', timeZone: 'UTC' });
const showDay = () => {
  const now = Date.parse('2026-09-01') + slider.value * DAY;
  const label = longDay.format(now);
  document.getElementById('today').textContent = label;
  slider.setAttribute('aria-valuetext', label);
  slider.style.setProperty('--done', `${(slider.value / slider.max) * 100}%`);
  let missed = 0;
  contracts.forEach((c) => {
    const left = Math.round((c.by - now) / DAY);
    if (left < 0) missed += c.cost;
    c.li.className = left < 0 ? 'gone' : left <= 45 ? 'soon' : '';
    c.state.textContent = left < 0 ? 'Too late, renewed' : left === 0 ? 'Last day to cancel' : left <= 45 ? `${left} ${left === 1 ? 'day' : 'days'} left to cancel` : c.text;
  });
  const sum = document.getElementById('sum');
  const amount = euro.format(missed);
  if (sum.textContent !== amount) sum.textContent = amount; // only a real change is read out
  sum.parentElement.classList.toggle('missed', missed > 0);
};
slider.addEventListener('input', showDay);
showDay();

// --- Example searches ---
const tries = document.querySelectorAll('[data-try]');
const typed = document.getElementById('typed');
let typing = 0;
tries.forEach((button) => button.addEventListener('click', () => {
  clearInterval(typing);
  const answers = [...tries].map((b) => document.getElementById(`try-${b.dataset.try}`));
  tries.forEach((b) => b.setAttribute('aria-pressed', String(b === button)));
  answers.forEach((a) => { a.hidden = true; });
  const text = button.textContent;
  const done = () => { typed.textContent = text; document.getElementById(`try-${button.dataset.try}`).hidden = false; };
  if (calm.matches) { done(); return; }
  let n = 0;
  typed.textContent = '';
  typing = setInterval(() => {
    typed.textContent = text.slice(0, ++n);
    if (n >= text.length) { clearInterval(typing); done(); }
  }, 22);
}));

if (navigator.clipboard) {
  document.querySelectorAll('.cmd').forEach((box) => {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'copy';
    button.textContent = 'Copy';
    button.addEventListener('click', async () => {
      try {
        await navigator.clipboard.writeText(box.querySelector('code').textContent);
        button.textContent = 'Copied';
      } catch {
        button.textContent = 'Select the text';
      }
      setTimeout(() => { button.textContent = 'Copy'; }, 2000);
    });
    box.append(button);
  });
}

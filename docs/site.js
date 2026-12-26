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

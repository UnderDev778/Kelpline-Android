// Fills in Spotify's form for an entry of one's own. It only writes what the user would
// have to copy there, and only into boxes that are empty. Reading and ticking Spotify's
// terms and pressing Save stay with the user, so it never touches those.
({ form, name, description, redirect, kinds }) => {
  const { origin, pathname } = new URL(form);
  if (window !== window.top || location.origin !== origin || window.kelplineFills) return;
  window.kelplineFills = true;
  const done = new WeakSet();
  // The page keeps what is in its boxes for itself and notices nothing that is just set.
  const write = (box, text) => {
    const kind = box instanceof HTMLTextAreaElement ? HTMLTextAreaElement : HTMLInputElement;
    Object.getOwnPropertyDescriptor(kind.prototype, 'value').set.call(box, text);
    for (const happened of ['input', 'change']) box.dispatchEvent(new Event(happened, { bubbles: true }));
  };
  const once = (id, text) => {
    const box = document.getElementById(id);
    if (!box || done.has(box)) return;
    if (!box.value) return write(box, text);
    // What was written last time is still there, so it was taken.
    done.add(box);
    if (box.value === text) return box;
  };
  // The address only counts once the button beside it was pressed.
  const add = box => {
    for (let near = box?.parentElement, i = 0; near && i < 5; near = near.parentElement, i++) {
      const button = [...near.querySelectorAll('button')].find(b => b.textContent.trim() === 'Add');
      if (button) return button.click();
    }
  };
  // What Kelpline asks for has boxes of its own: one for the playlists, one for playing.
  const tick = kind => {
    const label = [...document.querySelectorAll('label')].find(l => l.textContent.trim() === kind);
    const box = label && (label.control ?? label.querySelector('input[type=checkbox]'));
    if (!box || done.has(box)) return;
    done.add(box);
    if (!box.checked) box.click();
  };
  setInterval(() => {
    if (location.pathname.replace(/\/$/, '') !== pathname) return;
    once('name', name);
    once('description', description);
    add(once('newRedirectUri', redirect));
    kinds.forEach(tick);
  }, 300);
}

// Goes along on Spotify's pages for an entry of one's own, so that only what is really the
// user's to do is left: signing in, and agreeing to Spotify's terms.
//
// In the list of entries it opens the one that Kelpline made before, on whichever device, or
// else the form for a new one. There it writes what the user would have to copy, and only
// into boxes that are empty. Reading and ticking Spotify's terms and pressing Save stay with
// the user, so it never touches those, and only brings them into view.
({ list, form, name, description, redirect, kinds, turn }) => {
  const { origin, pathname: atList } = new URL(list);
  const atForm = new URL(form).pathname;
  if (window !== window.top || location.origin !== origin || window.kelplineHelps) return;
  window.kelplineHelps = true;
  const here = () => location.pathname.replace(/\/$/, '');
  const says = (part, word) => !part.children.length && part.textContent.trim() === word;

  // The list. Whoever comes back to it later wants to look around there.
  const looked = () => sessionStorage.kelplineTurn === String(turn);
  const entry = () => {
    const link = a => new RegExp(`^${atList}/[0-9a-f]{32}/?$`).test(new URL(a.href, origin).pathname);
    const links = root => [...root.querySelectorAll('a[href]')].filter(link);
    return links(document).find(a => {
      // The name can also stand beside the link, on the same card.
      let card = a;
      while (card.parentElement && links(card.parentElement).length === 1 && card.parentElement !== document.body) card = card.parentElement;
      return [a, card, ...card.querySelectorAll('*')].some(part => says(part, name));
    });
  };
  let seen = 0, waited = 0;
  const choose = () => {
    if (looked()) return;
    const own = entry();
    // The list is there for people who are signed in once it has its button for a new one. Its
    // entries can come a moment after that.
    if ([...document.querySelectorAll('a, button')].some(b => /^create( an)? app$/i.test(b.textContent.trim()))) seen++;
    waited++;
    if (!own && seen < 6 && waited < 50) return;
    // Whoever isn't signed in yet comes back here after that, and then it is their turn.
    if (own || seen) sessionStorage.kelplineTurn = turn;
    location.assign(own ? own.href : form);
  };

  // The form.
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
      const press = [...near.querySelectorAll('button')].find(b => b.textContent.trim() === 'Add');
      if (press) return press.click();
    }
  };
  // What Kelpline asks for has boxes of its own: one for the playlists, one for playing.
  const boxOf = right => {
    const label = [...document.querySelectorAll('label')].find(l => right(l.textContent.trim()));
    return label && (label.control ?? label.querySelector('input[type=checkbox]'));
  };
  const tick = kind => {
    const box = boxOf(text => text === kind);
    if (!box || done.has(box)) return;
    done.add(box);
    if (!box.checked) box.click();
  };
  let shown = false;
  const isTerms = text => /\bagree\b/i.test(text) && /\bterms\b/i.test(text);
  const fill = () => {
    once('name', name);
    once('description', description);
    add(once('newRedirectUri', redirect));
    kinds.forEach(tick);
    const boxes = ['name', 'description', 'newRedirectUri'].map(id => document.getElementById(id));
    const terms = boxOf(isTerms);
    if (shown || !terms || !boxes.every(box => box && done.has(box))) return;
    shown = true;
    terms.scrollIntoView({ block: 'center', behavior: 'smooth' });
  };

  setInterval(() => {
    if (here() === atList) choose();
    else if (here() === atForm) fill();
  }, 300);
}

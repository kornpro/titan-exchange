import { useEffect, useState } from 'react';

// Discard a response if the reader has already navigated to a different page.
export function useLoad(load, key) {
  const [state, setState] = useState({ key, pending: true });
  useEffect(() => {
    let active = true;
    setState({ key, pending: true });
    load().then(
      (value) => { if (active) setState({ key, value }); },
      (error) => { if (active) setState({ key, error: error.message }); },
    );
    return () => { active = false; };
  }, [key, load]);

  return state.key === key ? state : { pending: true };
}

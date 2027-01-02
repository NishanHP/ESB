import { useState } from 'react';
import { Navigate, useLocation } from 'react-router';
import { logIn, signUp, useAuth } from '../auth.jsx';

export function Login() {
  const { user } = useAuth();
  const { pathname } = useLocation();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);

  if (user === undefined) {
    return <p>Checking whether you're logged in</p>;
  }
  if (user) {
    return <Navigate to="/" replace />;
  }

  // Both lead away from this page, and back to the page that was asked for
  async function goTo(page) {
    setBusy(true);
    setError(null);
    try {
      await page(pathname === '/login' ? '/' : pathname);
    } catch (e) {
      setError(e.message);
      setBusy(false);
    }
  }

  return (
    <div className="narrow">
      <h1>Log in to order and track</h1>
      <div className="choices">
        <section>
          <h2>I have an account</h2>
          <button type="button" className="button" onClick={() => goTo(logIn)} disabled={busy}>Log in</button>
        </section>
        <section>
          <h2>I'm new here</h2>
          <button type="button" className="button plain" onClick={() => goTo(signUp)} disabled={busy}>Sign up</button>
        </section>
      </div>
      {error && <p role="alert" className="problem">{error}</p>}
    </div>
  );
}

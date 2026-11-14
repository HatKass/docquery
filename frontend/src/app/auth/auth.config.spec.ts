import { DEFAULT_AUTH_CONFIG, loadAuthConfig } from './auth.config';

const json = (body: unknown, contentType = 'application/json') =>
  (async () =>
    new Response(JSON.stringify(body), { status: 200, headers: { 'content-type': contentType } })) as unknown as typeof fetch;

describe('loadAuthConfig', () => {
  it('uses the runtime configuration of a deployment', async () => {
    const config = await loadAuthConfig(
      json({ authority: 'https://demo.example.com/auth/realms/docquery', clientId: 'docquery-frontend' }),
    );
    expect(config.authority).toBe('https://demo.example.com/auth/realms/docquery');
    expect(config.clientId).toBe('docquery-frontend');
    expect(config.scope).toBe(DEFAULT_AUTH_CONFIG.scope);
  });

  it('falls back to the local defaults without /config.json (ng serve)', async () => {
    const notFound = (async () => new Response('nope', { status: 404 })) as unknown as typeof fetch;
    expect(await loadAuthConfig(notFound)).toEqual(DEFAULT_AUTH_CONFIG);
    // The dev server answers unknown paths with index.html.
    expect(await loadAuthConfig(json('<html>', 'text/html'))).toEqual(DEFAULT_AUTH_CONFIG);
    const offline = (async () => {
      throw new TypeError('offline');
    }) as unknown as typeof fetch;
    expect(await loadAuthConfig(offline)).toEqual(DEFAULT_AUTH_CONFIG);
  });

  it('takes the demo account hint as given, so an empty one hides it', async () => {
    const config = await loadAuthConfig(json({ demoAccounts: '' }));
    expect(config.demoAccounts).toBe('');
    expect((await loadAuthConfig(json({ demoAccounts: 'viewer (password x)' }))).demoAccounts).toBe(
      'viewer (password x)',
    );
  });

  it('ignores empty or non-string values', async () => {
    const config = await loadAuthConfig(json({ authority: '', clientId: 42 }));
    expect(config).toEqual(DEFAULT_AUTH_CONFIG);
  });
});

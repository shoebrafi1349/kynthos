import { onMount, lazy, JSX, onCleanup, Show } from 'solid-js';
import { createMemoryHistory, MemoryRouter, Route } from '@solidjs/router';
import TitleBar from './components/Shell/TitleBar';
import Sidebar from './components/Shell/Sidebar';
import '@fontsource-variable/mulish';
import '@fontsource-variable/lexend';
import '@fontsource/bai-jamjuree/400.css';
import '@fontsource/bai-jamjuree/500.css';
import '@fontsource/bai-jamjuree/600.css';
import '@fontsource/bai-jamjuree/700.css';
import '@fontsource/jetbrains-mono/400.css';
import '@fontsource/jetbrains-mono/500.css';

import './App.css';
import './styles/kynthos-themes.css';
import './styles/kynthos.css';

import { Themes } from './api/theme/api';
import { Toaster, ToastProvider } from 'solid-notifications';
import { getVersion } from '@tauri-apps/api/app';
import PlayNotices from './components/Kynthos/PlayNotices';
import { convertFileSrc } from '@tauri-apps/api/core';
import { load as loadStore } from '@tauri-apps/plugin-store';
import { initRouteObserver } from './services/routeObserver';
import { SetupStore } from './stores/setup';
import SetupRoot from './pages/Setup/SetupRoot';
import HealthBanner from './components/Health/HealthBanner';
import ScreenLostBanner from './components/Health/ScreenLostBanner';
import { AddGameHost } from './components/AddGame/openAddGame';

const themeManager = Themes;

export const pageAbortController = new AbortController();

/** The setup assistant replaces the whole app until setup is done; opened later (away from home) it only covers the page. */
const fullWizard = () => SetupStore.gate() === 'wizard' && !!SetupStore.status() && SetupStore.status()?.state !== 'done';


// eslint-disable-next-line @typescript-eslint/no-unused-vars
function App(props: { children: number | boolean | Node | JSX.ArrayElement | (string & {}) | null | undefined; }) {
  let cleanupInterval: number | undefined;
  const history = createMemoryHistory();

  onMount(async () => {
    initRouteObserver(history);

    void SetupStore.init();

    await handleChangelog();

    try {
      await themeManager.applyStoredTheme();
    } catch (err) {
      console.error('Failed to load stored theme:', err);
    }

    try {
      const { applied, blur } = await themeManager.loadBackgroundState();
      if (applied) {
        const bgStore = await loadStore('background_store.json', { autoSave: false, defaults: {} });
        const imageLink = await bgStore.get<string>('background_image');
        const bgEl = document.querySelector('.background-style') as HTMLElement | null;
        const blurEl = document.querySelector('.background-blur-whole') as HTMLElement | null;
        if (imageLink && bgEl && blurEl) {
          bgEl.style.backgroundImage = `url(${convertFileSrc(imageLink)})`;
          blurEl.style.backdropFilter = `blur(${blur}px)`;
        }
      }
    } catch (err) {
      console.error('Failed to load background state:', err);
    }

    // Personal build: no startup update check. The updater feed is upstream's,
    // and its installer would update the official app, not this one.

  });
  onCleanup(() => {
    pageAbortController.abort();
    if (cleanupInterval !== undefined) {
      clearInterval(cleanupInterval);
    }
  });
  /** The upstream changelog is not Kynthos's: only remember which version ran. */
  async function handleChangelog() {
    localStorage.setItem("version", await getVersion());
  }

  const sidebarRoutes = [
    { path: '/', component: lazy(() => import('./pages/Play/Play')) },
    { path: '/library/:key', component: lazy(() => import('./pages/Library-01/GamePage/GamePage')) },
    { path: '/devices', component: lazy(() => import('./pages/Devices/Devices')) },
    { path: '/lights', component: lazy(() => import('./pages/Lights/Lights')) },
    { path: '/playtime', component: lazy(() => import('./pages/Playtime/PlaytimePage')) },
    { path: '/activity', component: lazy(() => import('./pages/Activity/ActivityPage')) },
    { path: '/this-pc', component: lazy(() => import('./pages/ThisPc/ThisPc')) },
    { path: '/setup-health', component: lazy(() => import('./pages/SetupHealth/SetupHealth')) },
    { path: '/settings', component: lazy(() => import('./pages/Settings-01/Settings')) },
    { path: '*404', component: lazy(() => import('./pages/Play/Play')) },
    { path: '*', component: lazy(() => import('./pages/Play/Play')) },
  ];

  return (
    <MemoryRouter
      history={history}
      base="/"
      root={(props) => {
        return (
          <ToastProvider positionY='bottom' limit={3} theme="dark">
            <Toaster />
            <PlayNotices />
            <AddGameHost />
            <div class={`d-app ${fullWizard() ? 's-wizard' : ''}`}>
              <div class="background-style absolute inset-0 bg-cover bg-center -z-2 pointer-events-none">
                <div class="background-blur-whole absolute inset-0 -z-1 pointer-events-none"></div>
              </div>

              <TitleBar />
              <Show when={!fullWizard()}>
                <Sidebar />
              </Show>
              <main class="d-main">
                <Show when={SetupStore.gate() !== 'loading'}>
                  <Show when={!fullWizard()}>
                    <div class="h-full overflow-y-auto no-scrollbar" id="scrollElement">
                      <HealthBanner />
                      <ScreenLostBanner />
                      {props.children}
                    </div>
                  </Show>
                  <Show when={SetupStore.gate() === 'wizard'}>
                    <div class={fullWizard() ? 'h-full' : 's-overlay'}>
                      <SetupRoot />
                    </div>
                  </Show>
                </Show>
              </main>
            </div>
          </ToastProvider>

        );
      }}
    >
      {sidebarRoutes.map((route) => (
        <Route path={route.path} component={route.component} />
      ))}
    </MemoryRouter>
  );
}

export default App;

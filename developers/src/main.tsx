import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { BrowserRouter } from "react-router";
import { App } from "./App.tsx";
import { EnvProvider } from "./lib/env.tsx";
import { ThemeProvider } from "./lib/theme.tsx";
import "./styles/site.css";

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <BrowserRouter>
      <ThemeProvider>
        <EnvProvider>
          <App />
        </EnvProvider>
      </ThemeProvider>
    </BrowserRouter>
  </StrictMode>,
);

import type { Metadata } from "next";
import { Geist, Geist_Mono } from "next/font/google";
import { ViewTransitions } from "next-view-transitions";
import "sileo/styles.css";
import "./globals.css";
import { Providers } from "./providers";

const geistSans = Geist({
  variable: "--font-geist-sans",
  subsets: ["latin"],
});

const geistMono = Geist_Mono({
  variable: "--font-geist-mono",
  subsets: ["latin"],
});

export const metadata: Metadata = {
  title: "JChat",
  description: "Mensajería privada para continuar tus conversaciones.",
  applicationName: "JChat",
  icons: {
    icon: [
      { url: "/favicon.ico?v=20261216", type: "image/x-icon" },
      { url: "/img/logo.png?v=20261216", type: "image/png" },
    ],
    shortcut: [{ url: "/favicon.ico?v=20261216", type: "image/x-icon" }],
    apple: [{ url: "/img/logo.png", type: "image/png" }],
  },
};

export default function RootLayout({ children }: LayoutProps<"/">) {
  return (
    <html
      lang="es"
      className={`${geistSans.variable} ${geistMono.variable} h-full antialiased`}
      suppressHydrationWarning
    >
      <body className="min-h-full flex flex-col">
        <ViewTransitions>
          <Providers>{children}</Providers>
        </ViewTransitions>
      </body>
    </html>
  );
}

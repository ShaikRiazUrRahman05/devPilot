import type { NextConfig } from "next";

// In production the browser talks only to this Next.js app; /api and the OAuth endpoints are proxied
// to the Spring Boot backend. That keeps the session cookie first-party (same site), so it works in
// browsers that block third-party cookies. Locally, BACKEND_URL is unset and the client calls
// http://localhost:8080 directly.
const backendUrl = process.env.BACKEND_URL?.replace(/\/$/, "");

const nextConfig: NextConfig = {
  async rewrites() {
    if (!backendUrl) return [];
    return [
      { source: "/api/:path*", destination: `${backendUrl}/api/:path*` },
      { source: "/oauth2/:path*", destination: `${backendUrl}/oauth2/:path*` },
      { source: "/login/oauth2/:path*", destination: `${backendUrl}/login/oauth2/:path*` },
    ];
  },
};

export default nextConfig;

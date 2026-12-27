/** @type {import('next').NextConfig} */
const nextConfig = {
  output: "standalone",
  // No "X-Powered-By: Next.js".
  poweredByHeader: false,
  images: {
    unoptimized: true,
  },
  // The folder name is the version: a changed file goes in a new folder.
  headers: async () => [
    {
      source: "/landing/v8/:path*",
      headers: [{ key: "Cache-Control", value: "public, max-age=31536000, immutable" }],
    },
  ],
}

export default nextConfig

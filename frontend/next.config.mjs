/** @type {import('next').NextConfig} */
const nextConfig = {
  output: "standalone",
  // No "X-Powered-By: Next.js".
  poweredByHeader: false,
  images: {
    unoptimized: true,
  },
}

export default nextConfig

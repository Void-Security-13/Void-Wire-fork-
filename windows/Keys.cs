using System;
using System.Linq;
using System.Numerics;
using System.Security.Cryptography;

namespace VoidWire
{
    /// <summary>Curve25519, for showing public keys and making keys for empty tunnels.</summary>
    public static class Keys
    {
        private static readonly BigInteger P = BigInteger.Pow(2, 255) - 19;

        public static string NewPrivate()
        {
            var key = new byte[32];
            using (var random = RandomNumberGenerator.Create()) random.GetBytes(key);
            key[0] &= 248;
            key[31] = (byte)((key[31] & 127) | 64);
            return Convert.ToBase64String(key);
        }

        public static string Public(string privateKey)
        {
            byte[] k;
            try { k = Convert.FromBase64String(privateKey); }
            catch (FormatException) { return ""; }
            if (k.Length != 32) return "";
            k[0] &= 248;
            k[31] = (byte)((k[31] & 127) | 64);
            BigInteger x1 = 9, x2 = 1, z2 = 0, x3 = 9, z3 = 1;
            var swap = 0;
            for (var t = 254; t >= 0; t--)
            {
                var bit = (k[t / 8] >> (t % 8)) & 1;
                if ((swap ^ bit) == 1) { var a0 = x2; x2 = x3; x3 = a0; var a1 = z2; z2 = z3; z3 = a1; }
                swap = bit;
                var a = (x2 + z2) % P;
                var aa = a * a % P;
                var b = (x2 - z2 + P) % P;
                var bb = b * b % P;
                var e = (aa - bb + P) % P;
                var c = (x3 + z3) % P;
                var d = (x3 - z3 + P) % P;
                var da = d * a % P;
                var cb = c * b % P;
                x3 = (da + cb) * (da + cb) % P;
                z3 = x1 * ((da - cb + P) * (da - cb + P) % P) % P;
                x2 = aa * bb % P;
                z2 = e * ((aa + 121665 * e) % P) % P;
            }
            if (swap == 1) { x2 = x3; z2 = z3; }
            var result = (x2 * BigInteger.ModPow(z2, P - 2, P) % P).ToByteArray();
            return Convert.ToBase64String(result.Concat(new byte[32]).Take(32).ToArray());
        }
    }
}

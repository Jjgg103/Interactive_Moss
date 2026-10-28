package com.mycompany.interactive_moss.Python_Scripts;

/**
 * Modelos físicos de los controles físicos: el factor de Lamb-Mössbauer y el
 * desplazamiento Doppler de segundo orden en el modelo de Debye (mismas
 * fórmulas que nexus.theory), la imanación de campo medio (Brillouin) y la
 * relación entre las áreas de los picos y la orientación respecto al haz.
 */
public final class FisicaMossbauer {
    private static final double C = 299792458.0;            // m/s
    private static final double K_B_EV = 8.617333262e-5;     // eV/K
    private static final double K_B_J = 1.380649e-23;        // J/K
    private static final double U_EV = 931.49410242e6;       // energía en reposo de 1 u (eV)
    private static final double U_KG = 1.66053906660e-27;    // kg

    private FisicaMossbauer() {}

    /**
     * Factor de Lamb-Mössbauer en el modelo de Debye.
     * f = exp(-(6 E_R / k θ) [1/4 + (T/θ)² ∫₀^{θ/T} x/(eˣ-1) dx]),  E_R = E² / 2Mc²
     */
    public static double lambMoessbauer(double temperatura, double debye, double energiaEv, double masaU) {
        double recoil = energiaEv * energiaEv / (2.0 * masaU * U_EV);
        double r = temperatura / debye;
        double termino = 0.25;
        if (r > 0) {
            termino += r * r * integral(1, 1.0 / r);
        }
        return Math.exp(-6.0 * recoil / (K_B_EV * debye) * termino);
    }

    /**
     * Desplazamiento Doppler de segundo orden en el modelo de Debye (mm/s).
     * δ = -(9 k θ / 16 M c) [1 + 8 (T/θ)⁴ ∫₀^{θ/T} x³/(eˣ-1) dx]
     */
    public static double dopplerSegundoOrden(double temperatura, double debye, double masaU) {
        double r = temperatura / debye;
        double termino = 1.0;
        if (r > 0) {
            termino += 8.0 * Math.pow(r, 4) * integral(3, 1.0 / r);
        }
        return -9.0 * K_B_J * debye / (16.0 * masaU * U_KG * C) * termino * 1000.0;
    }

    /**
     * Imanación reducida M(T)/M(0) en campo medio: solución de m = B_S(3S/(S+1) · Tc/T · m).
     * Vale 1 a 0 K y 0 a partir de la temperatura de orden.
     */
    public static double imanacionReducida(double temperatura, double temperaturaOrden, double spin) {
        if (spin <= 0 || temperatura >= temperaturaOrden) return 0.0;
        if (temperatura <= 0) return 1.0;
        double a = 3.0 * spin / (spin + 1.0) * temperaturaOrden / temperatura;
        // g(m) = B_S(a m) - m es positiva cerca de 0 y negativa en 1: bisección
        double bajo = 1e-12, alto = 1.0;
        for (int i = 0; i < 100; i++) {
            double m = 0.5 * (bajo + alto);
            if (brillouin(spin, a * m) > m) bajo = m; else alto = m;
        }
        return 0.5 * (bajo + alto);
    }

    // --- Áreas de los picos (transición dipolar 1/2 → 3/2, como en ⁵⁷Fe, en muestra delgada) ---

    /**
     * Razón A2/A3 del sextete con el campo hiperfino a θ grados del haz:
     * x = 4 sin²θ / (1 + cos²θ). Vale 0 a 0°, 2 a 54.7° (como un polvo) y 4 a 90°.
     */
    public static double razonSextete(double thetaGrados) {
        double c2 = Math.pow(Math.cos(Math.toRadians(thetaGrados)), 2);
        return 4.0 * (1.0 - c2) / (1.0 + c2);
    }

    // Ángulo (0 a 90°) que da la razón A2/A3 x: cos²θ = (4 - x) / (4 + x)
    public static double anguloSextete(double razon) {
        double x = Math.max(0.0, Math.min(4.0, razon));
        return Math.toDegrees(Math.acos(Math.sqrt((4.0 - x) / (4.0 + x))));
    }

    /**
     * Ángulo β (0 a 90°) entre el eje principal del gradiente de campo eléctrico (η = 0) y el haz
     * que da la razón A+/A- del doblete, con A+ la línea ±3/2 (a velocidad mayor si QS > 0):
     * r = 3 (1 + cos²β) / (5 - 3 cos²β), de 0.6 a 90° a 3 a 0°  →  cos²β = (5r - 3) / (3 (1 + r))
     */
    public static double anguloDoblete(double razon) {
        double r = Math.max(0.6, Math.min(3.0, razon));
        double c2 = (5.0 * r - 3.0) / (3.0 * (1.0 + r));
        return Math.toDegrees(Math.acos(Math.sqrt(Math.max(0.0, Math.min(1.0, c2)))));
    }

    /** Razón A+/A- del doblete con el gradiente a β grados del haz (inversa de anguloDoblete). */
    public static double razonDoblete(double betaGrados) {
        double c2 = Math.pow(Math.cos(Math.toRadians(betaGrados)), 2);
        return 3.0 * (1.0 + c2) / (5.0 - 3.0 * c2);
    }

    // Función de Brillouin B_S(x)
    private static double brillouin(double s, double x) {
        double c1 = (2 * s + 1) / (2 * s);
        double c2 = 1 / (2 * s);
        return c1 * coth(c1 * x) - c2 * coth(c2 * x);
    }

    private static double coth(double x) {
        // Para x pequeño, coth(x) ≈ 1/x + x/3 evita la cancelación numérica
        return Math.abs(x) < 1e-6 ? 1 / x + x / 3 : 1 / Math.tanh(x);
    }

    // ∫₀^limite xⁿ/(eˣ-1) dx por Simpson. Por encima de x = 60 el integrando es despreciable.
    private static double integral(int n, double limite) {
        double b = Math.min(limite, 60.0);
        int pasos = 2000;
        double h = b / pasos;
        double suma = integrando(n, 0) + integrando(n, b);
        for (int i = 1; i < pasos; i++) {
            suma += integrando(n, i * h) * (i % 2 == 0 ? 2 : 4);
        }
        return suma * h / 3;
    }

    private static double integrando(int n, double x) {
        if (x == 0) return n == 1 ? 1.0 : 0.0;   // límite de xⁿ/(eˣ-1) en 0
        return Math.pow(x, n) / Math.expm1(x);
    }
}

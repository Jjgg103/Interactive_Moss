# fisica.py
# Modelos físicos compartidos por la ventana interactiva (InteractiveSpectrum.py) y la
# verificación de espectros (analisis.py): el factor de Lamb-Mössbauer y el desplazamiento
# Doppler de segundo orden en el modelo de Debye (mismas fórmulas que nexus.theory), la
# imanación de campo medio (Brillouin) y las razones de áreas de los picos. Son las mismas
# fórmulas que FisicaMossbauer.java: un cambio aquí hay que repetirlo allí (salvo
# imanacion_kuzmin, que solo usa la verificación de espectros).
#
# No importa Nexus ni la interfaz gráfica: se carga rápido.
import math
from fractions import Fraction

import numpy as np
from scipy.integrate import quad

C = 299792458.0            # m/s
K_B_EV = 8.617333262e-5    # eV/K
K_B_J = 1.380649e-23       # J/K
U_EV = 931.49410242e6      # energía en reposo de 1 u (eV)
U_KG = 1.66053906660e-27   # kg
MASA_FE57 = 56.9353928     # u


def _integral_debye(n, limite):
    # ∫₀^limite xⁿ/(eˣ-1) dx. Por encima de x = 60 el integrando es despreciable
    integrando = lambda x: x**n / np.expm1(x) if x > 0 else (1.0 if n == 1 else 0.0)
    return quad(integrando, 0.0, min(limite, 60.0))[0]


def lamb_moessbauer(temperatura, debye, energia_ev, masa_u):
    # f = exp(-(6 E_R / k θ) [1/4 + (T/θ)² ∫₀^{θ/T} x/(eˣ-1) dx]),  E_R = E² / 2Mc²
    recoil = energia_ev**2 / (2.0 * masa_u * U_EV)
    r = temperatura / debye
    termino = 0.25 + (r * r * _integral_debye(1, 1.0 / r) if r > 0 else 0.0)
    return math.exp(-6.0 * recoil / (K_B_EV * debye) * termino)


def doppler_segundo_orden(temperatura, debye, masa_u):
    # δ = -(9 k θ / 16 M c) [1 + 8 (T/θ)⁴ ∫₀^{θ/T} x³/(eˣ-1) dx]  (mm/s)
    r = temperatura / debye
    termino = 1.0 + (8.0 * r**4 * _integral_debye(3, 1.0 / r) if r > 0 else 0.0)
    return -9.0 * K_B_J * debye / (16.0 * masa_u * U_KG * C) * termino * 1000.0


def _coth(x):
    # Para x pequeño, coth(x) ≈ 1/x + x/3 evita la cancelación numérica
    return 1 / x + x / 3 if abs(x) < 1e-6 else 1 / math.tanh(x)


def _brillouin(s, x):
    c1 = (2 * s + 1) / (2 * s)
    c2 = 1 / (2 * s)
    return c1 * _coth(c1 * x) - c2 * _coth(c2 * x)


def imanacion_reducida(temperatura, temperatura_orden, spin):
    # M(T)/M(0) en campo medio: solución de m = B_S(3S/(S+1) · Tc/T · m), por bisección
    if spin <= 0 or temperatura >= temperatura_orden:
        return 0.0
    if temperatura <= 0:
        return 1.0
    a = 3.0 * spin / (spin + 1.0) * temperatura_orden / temperatura
    bajo, alto = 1e-12, 1.0
    for _ in range(100):
        m = 0.5 * (bajo + alto)
        if _brillouin(spin, a * m) > m:
            bajo = m
        else:
            alto = m
    return 0.5 * (bajo + alto)


def imanacion_kuzmin(temperatura, temperatura_orden, s, p):
    """
    M(T)/M(0) con la fórmula de Kuz'min (Phys. Rev. Lett. 94, 107204, 2005):
    m = [1 - s·t^(3/2) - (1 - s)·t^p]^(1/3), t = T/T_orden. El término t^(3/2) es el de las
    ondas de espín (ley de Bloch), que el campo medio no tiene: con él la imanación baja más
    deprisa a baja temperatura. Para el hierro, s = 0.35 y p = 4 (Kuz'min); con ellos el campo
    del α-Fe pasa de 33.1 T a 295 K a 33.75 T a 4.2 K (33.9 en el Mössbauer Mineral Handbook;
    el campo medio da 33.27).
    """
    t = temperatura / temperatura_orden
    if t >= 1:
        return 0.0
    return max(1 - s * t ** 1.5 - (1 - s) * t ** p, 0.0) ** (1 / 3)


def razon_sextete(theta):
    # A2/A3 con el campo a θ grados del haz: 4 sin²θ / (1 + cos²θ)
    c2 = math.cos(math.radians(theta))**2
    return 4.0 * (1.0 - c2) / (1.0 + c2)


def angulo_sextete(razon):
    # Ángulo (0 a 90°) que da la razón A2/A3: cos²θ = (4 - x) / (4 + x)
    x = min(4.0, max(0.0, razon))
    return math.degrees(math.acos(math.sqrt((4.0 - x) / (4.0 + x))))


def angulo_doblete(razon):
    # Ángulo β del gradiente con el haz que da A+/A-: cos²β = (5r - 3) / (3 (1 + r))
    r = min(3.0, max(0.6, razon))
    c2 = (5.0 * r - 3.0) / (3.0 * (1.0 + r))
    return math.degrees(math.acos(math.sqrt(min(1.0, max(0.0, c2)))))


def leer_spin(texto):
    """Spin escrito como "5/2", "1" o "2.5"."""
    return float(Fraction(texto.strip()))

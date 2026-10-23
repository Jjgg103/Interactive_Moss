# analisis.py
# Verificación de un espectro experimental (subcomando "verificar" de moss_engine), de ⁵⁷Fe o de
# otro isótopo con transición 1/2 → 3/2 (¹¹⁹Sn, ¹²⁵Te, ¹⁶⁹Tm...): el sextete tiene la misma
# estructura y solo cambian las posiciones de sus líneas, que dan los factores g.
#
# En lugar de recorrer materiales y parámetros con Nexus (muy costoso), el espectro se
# descompone en componentes (singletes, dobletes y sextetes) con un ajuste analítico de
# lorentzianas en la aproximación de absorbente delgado, que tarda milisegundos, y los
# parámetros hiperfinos obtenidos (IS, QS, B), con su incertidumbre, se comparan
# estadísticamente con las "huellas" de los materiales de la biblioteca
# (HuellasMateriales.txt y las que añade el usuario).
#
# Pasos:
#   1. Preparar: leer el archivo; si es por canal, calibrar (con un espectro de α-Fe, un .cal
#      de Recoil o la velocidad máxima del transductor) y plegar.
#   2. Descomponer: búsqueda en haz que añade componentes mientras el criterio BIC mejore.
#      Las descomposiciones casi igual de buenas se devuelven como alternativas.
#   3. Verificar: formar hipótesis (materiales de la biblioteca con cada sitio asignado a un
#      componente) y probarlas con una prueba χ² que combina la incertidumbre del ajuste y la
#      de la huella. Si la escala de velocidad (k) o la referencia del IS (δ) no se conocen, se
#      ajustan en cada hipótesis: el valor real es k·(medido) + δ, lineal en k y δ. Las
#      hipótesis se ordenan por probabilidad; la fórmula química de la muestra, si se da,
#      descarta los materiales con elementos que la muestra no tiene.
#
# Los datos experimentales que el usuario no conoce (punto de plegado, referencia del IS,
# escala de velocidad, anchura mínima, pendiente de la línea base) se dejan libres y se ajustan.
# Cuantos más se dejan libres, menos grados de libertad quedan para confirmar una hipótesis:
# con 0 o menos, el material es compatible pero no se puede confirmar ("indeterminado").
import os
import re
from dataclasses import dataclass, field
from functools import lru_cache

import numpy as np

from fisica import MASA_FE57, doppler_segundo_orden, imanacion_kuzmin, imanacion_reducida, leer_spin

C_MM = 299792458e3              # velocidad de la luz en mm/s
MAGNETON_NUCLEAR = 3.15245125844e-8   # eV/T

# Posiciones de las líneas del α-Fe a temperatura ambiente (33.0 T, mm/s): las del sextete
# escalan con el campo. Son las que usa la calibración, así que el IS sale respecto al α-Fe.
CAMPO_ALFA_FE = 33.0
LINEAS_ALFA_FE = np.array([-5.3123, -3.0760, -0.8397, 0.8397, 3.0760, 5.3123])
# Desplazamiento cuadrupolar en el sextete: las líneas 1 y 6 se mueven +ε y las 2-5, -ε (2ε = QS)
SIGNO_CUADRUPOLO = np.array([1, -1, -1, -1, -1, 1])

# Comparación con las huellas: dispersión propia de cada huella (muestras distintas, pequeñas
# diferencias de temperatura o de calibración), que se suma en cuadratura a la del ajuste.
# Se acepta la coincidencia si la probabilidad (prueba χ²) es al menos PROBABILIDAD_MINIMA.
SIGMA_HUELLA = {"is": 0.04, "qs": 0.06, "campo": 0.6}   # mm/s, mm/s, T
# Un singlete puede ser un doblete sin resolver: su QS se toma 0 ± la anchura natural de la línea
# del isótopo (0.097 mm/s en ⁵⁷Fe; 0.33 en ¹¹⁹Sn), ver sigma_qs_singlete()
SIGMA_AREA = 0.10            # parte del área de cada sitio de un material: varía entre muestras reales
PROBABILIDAD_MINIMA = 0.05
AREA_MINIMA = 0.03   # componentes con menos área relativa no cuentan en el veredicto

MAX_COMPONENTES = 3
MEJORA_BIC = 10.0    # un componente nuevo se acepta solo si baja el BIC al menos esto
FINALISTAS = 3       # puntos de partida que pasan del ajuste rápido (solo el componente nuevo) al completo
HAZ = 3              # modelos que se siguen ampliando en cada paso (búsqueda en haz)
MAX_ALTERNATIVAS = 2
PRESELECCION = 12    # puntos de partida que se ajustan (de los que más prometen sin ajustar)

# Parámetros de cada tipo de componente (además de la línea base común)
PARAMETROS = {
    "singlete": ["is", "anchura", "profundidad"],
    "doblete": ["is", "qs", "anchura", "profundidad", "razon"],
    "sextete": ["is", "qs", "campo", "anchura", "profundidad", "razon23"],
    # Con una distribución gaussiana del QS o del campo (desviación típica sigma_qs, sigma_campo):
    # líneas anchas de muestras desordenadas, partículas pequeñas o sitios poco definidos
    "doblete_dist": ["is", "qs", "sigma_qs", "anchura", "profundidad", "razon"],
    "sextete_dist": ["is", "qs", "campo", "sigma_campo", "anchura", "profundidad", "razon23"],
}
# Intervalos físicos del ⁵⁷Fe: un ajuste fuera de ellos estaría imitando otra cosa (ruido, línea
# base). Los de otros isótopos se derivan de estos (ver Isotopo)
LIMITES = {
    "is": (-0.5, 1.6), "qs": (-4.0, 4.0), "campo": (5.0, 60.0), "anchura": (0.15, 3.0),
    "profundidad": (0.0, 1.0), "razon23": (0.0, 4.0), "razon": (0.25, 4.0),
    "sigma_qs": (0.0, 2.0), "sigma_campo": (0.0, 15.0),
}
# Un sextete muy ancho imita una línea base curva o una absorción ancha sin estructura: se limita
LIMITES_TIPO = {"sextete": {"anchura": (0.15, 1.0), "qs": (-1.0, 1.0)},
                "sextete_dist": {"anchura": (0.15, 1.0), "qs": (-1.0, 1.0)}}
# IS y QS posibles de otros isótopos (respecto a su patrón habitual); sin entrada, unos amplios
INTERVALOS_ISOTOPO = {
    "Sn119": {"is": (-0.5, 4.8), "qs": (-5.0, 5.0)},   # respecto a CaSnO3 / BaSnO3
}
INTERVALOS_DEFECTO = {"is": (-5.0, 5.0), "qs": (-8.0, 8.0)}


@dataclass
class Isotopo:
    """
    Lo que el análisis necesita de un isótopo con transición 1/2 → 3/2: las seis líneas del
    sextete (velocidad por tesla, ordenadas), su intensidad en polvo (3, x, 1 según la clase:
    |m_e| = 3/2, Δm = 0, el resto), el signo del desplazamiento cuadrupolar de cada una (+ si
    |m_e| = 3/2), la anchura natural de la línea (mm/s), la masa (u) y los límites físicos.
    """
    nombre: str
    coef: np.ndarray
    clase: np.ndarray           # 0: |m_e| = 3/2 (intensidad 3), 1: Δm = 0 (x), 2: resto (1)
    signo_q: np.ndarray
    anchura_natural: float
    masa: float
    limites: dict
    limites_tipo: dict

    @property
    def anchura_inicial(self):
        return 3.0 * self.anchura_natural    # la de una línea típica (fuente y absorbente, algo ensanchada)


def isotopo_fe57():
    """⁵⁷Fe con las posiciones del α-Fe (las de la calibración) en lugar de las de los factores g:
    así el campo del α-Fe sale exactamente 33.0 T."""
    return Isotopo("Fe57", LINEAS_ALFA_FE / CAMPO_ALFA_FE, np.array([0, 1, 2, 2, 1, 0]), SIGNO_CUADRUPOLO,
                   0.0970, MASA_FE57, LIMITES, LIMITES_TIPO)


def isotopo_desde_datos(nombre, g_fundamental, g_excitado, energia, anchura_natural, masa):
    """Isótopo 1/2 → 3/2 a partir de sus factores g (las seis transiciones magnéticas dipolares,
    Δm = 0, ±1). Los límites de anchura escalan con la anchura natural (los del ⁵⁷Fe, en múltiplos
    de 2Γ); los de IS y QS, los de INTERVALOS_ISOTOPO."""
    transiciones = [(mg, me) for mg in (-0.5, 0.5) for me in (-1.5, -0.5, 0.5, 1.5) if abs(me - mg) <= 1]
    coef = np.array([C_MM * MAGNETON_NUCLEAR * (g_fundamental * mg - g_excitado * me) / energia
                     for mg, me in transiciones])
    clase = np.array([0 if abs(me) == 1.5 else 1 if me == mg else 2 for mg, me in transiciones])
    signo = np.array([1 if abs(me) == 1.5 else -1 for _, me in transiciones])
    orden = np.argsort(coef)
    factor = 2 * anchura_natural / (2 * 0.0970)         # anchuras relativas a las del ⁵⁷Fe
    intervalos = INTERVALOS_ISOTOPO.get(nombre, INTERVALOS_DEFECTO)
    limites = dict(LIMITES, **intervalos, anchura=(0.15 * factor, 3.0 * factor), campo=(1.0, 60.0))
    limites_tipo = {t: {"anchura": (0.15 * factor, 1.0 * factor), "qs": (-1.0, 1.0)} for t in LIMITES_TIPO}
    return Isotopo(nombre, coef[orden], clase[orden], signo[orden], anchura_natural, masa, limites, limites_tipo)


def cargar_isotopo(nombre, carpeta):
    """El isótopo con los datos de DatosIsotopos.txt y NuclearIsotopos.txt (los escribe
    "moss_engine listar"). ValueError si no es 1/2 → 3/2 o faltan datos."""
    if nombre == "Fe57":
        return isotopo_fe57()

    def leer(archivo):
        with open(os.path.join(carpeta, archivo), encoding="utf-8") as f:
            for linea in f:
                if linea.startswith(nombre + "="):
                    return [float(x) for x in linea.split("=", 1)[1].split(";")]
        return None

    datos, nuclear = leer("DatosIsotopos.txt"), leer("NuclearIsotopos.txt")
    if datos is None or nuclear is None or len(datos) < 4:
        raise ValueError(f"No hay datos nucleares de {nombre}")
    energia, masa, spin_g, spin_e = datos[:4]
    if (spin_g, spin_e) != (0.5, 1.5):
        raise ValueError(f"{nombre} ({spin_g:g} → {spin_e:g}): por ahora solo se analizan isótopos con "
                         "transición 1/2 → 3/2 (como ⁵⁷Fe y ¹¹⁹Sn)")
    return isotopo_desde_datos(nombre, nuclear[0], nuclear[1], energia, nuclear[2], masa)


# Isótopo del análisis en curso: cada ejecución del motor analiza un espectro, de un isótopo
ISO = isotopo_fe57()


def usar_isotopo(iso):
    global ISO
    ISO = iso


def sigma_qs_singlete():
    return ISO.anchura_natural


# Desviación típica del logaritmo de la asimetría de un doblete en el término a priori: una
# asimetría de 2 (o 1/2) cuesta lo mismo que un punto a 1.4σ del ajuste
SIGMA_LN_RAZON = 0.5
# Valor inicial de la distribución al probar la versión con distribución de un componente
SIGMA_INICIAL = {"sigma_qs": 0.2, "sigma_campo": 2.0}
# Línea base: base · (1 + pendiente · v), por si el espectro no está bien plegado o normalizado
LIMITE_PENDIENTE = 0.02   # por mm/s
# Desplazamiento de la referencia del IS cuando no se conoce
LIMITE_REFERENCIA = 0.5   # mm/s
# Parámetros que cambian con la escala de velocidad (el IS, además, con la referencia)
ESCALAN = ("is", "qs", "campo", "anchura", "sigma_qs", "sigma_campo")
MAX_HIPOTESIS = 5
CHI2_INDETERMINADA = 4.0   # sin grados de libertad, la hipótesis vale si el ajuste no se sale de sus límites
# Temperatura: la de las huellas sin T=..., la de Debye si no se conoce y la rejilla con la
# temperatura de la medida libre
TEMPERATURA_AMBIENTE = 295.0
DEBYE_DEFECTO = 400.0
TEMPERATURAS_LIBRE = np.geomspace(4.0, 1000.0, 48)


@dataclass
class Opciones:
    """Datos experimentales: None = libre (se ajusta)."""
    anchura_min: float | None = None     # mm/s: ninguna línea más estrecha que esto
    pendiente: float | None = None       # pendiente de la línea base, por mm/s
    referencia_is: float | None = 0.0    # mm/s que se suman al IS para tenerlo respecto al α-Fe
    escala: tuple = (1.0, 1.0)           # intervalo de k (velocidad real = k · medida); iguales = conocida
    elementos: set | None = None         # elementos de la muestra; None = sin filtrar
    temperatura: float | None = TEMPERATURA_AMBIENTE   # K, de la medida

    @property
    def escala_libre(self):
        return self.escala[0] != self.escala[1]

    def limites(self, tipo, nombre):
        """Límites del valor medido. Los de LIMITES son físicos: con la escala o la referencia
        libres (o una referencia conocida distinta de 0), el valor medido es (físico − δ)/k."""
        a, b = ISO.limites_tipo.get(tipo, {}).get(nombre, ISO.limites[nombre])
        if nombre == "anchura" and self.anchura_min is not None:
            a = max(a, self.anchura_min)
            b = max(b, a + 0.05)
        if nombre in ESCALAN:
            if nombre != "is":
                deltas = (0.0,)
            elif self.referencia_is is None:
                deltas = (-LIMITE_REFERENCIA, LIMITE_REFERENCIA)
            else:
                deltas = (self.referencia_is,)
            extremos = [(x - d) / k for x in (a, b) for d in deltas for k in self.escala]
            a, b = min(extremos), max(extremos)
        return a, b


@dataclass
class Modelo:
    """Una descomposición: tipos de los componentes, parámetros (línea base y componentes), χ²,
    incertidumbres y el resultado de la comparación con la biblioteca."""
    tipos: list
    x: np.ndarray
    chi2: float
    bic: float = 0.0
    sigma: np.ndarray | None = None
    fracciones: np.ndarray | None = None
    sigma_fracciones: np.ndarray | None = None
    veredicto: str = "no"
    confianza: str = ""
    hipotesis: list = field(default_factory=list)
    descartados: int = 0      # materiales descartados por la fórmula química


# ---------------------------------------------------------------- 1. Preparar

def leer_espectro(ruta):
    """Columnas numéricas del archivo (separadas por espacios, tabuladores, comas o punto y coma).
    Se ignoran las líneas que no son números, como hace la interfaz Java."""
    filas = []
    with open(ruta, encoding="latin-1") as f:
        for linea in f:
            partes = [p for p in re.split(r"[\s,;]+", linea.strip()) if p]
            if not partes:
                continue
            try:
                valores = [float(p) for p in partes]
            except ValueError:
                continue
            if filas and len(valores) < len(filas[0]):
                continue
            filas.append(valores[:len(filas[0])] if filas else valores)
    if len(filas) < 2:
        raise ValueError(f"{ruta}: no hay datos numéricos")
    return np.array(filas)


def leer_calibracion_recoil(ruta, n):
    """Velocidad de cada canal con las rectas v = a·posición + b de cada mitad (LHS, RHS) de un
    .cal de Recoil. Las posiciones de Recoil son el índice del canal (desde 0) + 0.5: así lo dan
    sus picos de calibración comparados con un ajuste del espectro de α-Fe. Recoil guarda
    además una corrección por spline cuyos coeficientes no están en el archivo: no se aplica."""
    with open(ruta, encoding="latin-1") as f:
        lineas = [l.strip() for l in f]
    try:
        rectas = [tuple(float(x) for x in linea.split()[:2]) for linea in lineas[2:4]]
    except ValueError:
        rectas = []
    if len(rectas) != 2 or any(len(r) != 2 for r in rectas):
        raise ValueError(f"{ruta}: no es un archivo de calibración de Recoil")
    posicion = np.arange(n) + 0.5
    mitad = n // 2
    (a1, b1), (a2, b2) = rectas
    return np.concatenate([a1 * posicion[:mitad] + b1, a2 * posicion[mitad:] + b2])


def plegar(cuentas, v, subida):
    """Suma de las dos ramas de la onda (la que sube y la que baja): las cuentas de la rama que
    baja se interpolan en las velocidades de la que sube. Devuelve velocidades y cuentas."""
    vs, cs = v[subida], cuentas[subida]
    vb, cb = v[~subida], cuentas[~subida]
    os_, ob = np.argsort(vs), np.argsort(vb)
    vs, cs, vb, cb = vs[os_], cs[os_], vb[ob], cb[ob]
    dentro = (vs >= vb[0]) & (vs <= vb[-1])
    return vs[dentro], cs[dentro] + np.interp(vs[dentro], vb, cb)


def lorentziana(v, centro, anchura):
    """Lorentziana de altura 1 y anchura total a media altura 'anchura'."""
    m = anchura / 2
    return m * m / ((v - centro) ** 2 + m * m)


def calibrar_alfa_fe(cuentas):
    """
    Calibración propia con un espectro de α-Fe por canal (onda triangular): en cada mitad se
    ajusta el perfil completo del sextete (IS = 0, B = 33 T por definición) con la velocidad
    como función del canal, v = a·i + b (+ c·(i − centro)² si mejora el BIC: no linealidad del
    transductor). La primera mitad es la rama que sube, como en Recoil: el α-Fe es simétrico y
    no permite saber el sentido. Devuelve la velocidad de cada canal y un dict con la calidad.
    """
    from scipy.optimize import least_squares
    from scipy.signal import find_peaks

    n = len(cuentas)
    mitad = n // 2
    velocidades, info = np.empty(n), {"anchura": [], "chi2": [], "cuadratica": [], "desviacion": []}
    for inicio, fin, signo in ((0, mitad, 1), (mitad, n, -1)):
        i = np.arange(inicio, fin, dtype=float)
        c = np.asarray(cuentas[inicio:fin], dtype=float)
        s = np.sqrt(np.maximum(c, 1))
        centro = i.mean()
        suave = np.convolve(c, np.ones(5) / 5, mode="same")
        picos, prop = find_peaks(-suave[2:-2], prominence=4 * np.median(s) / np.sqrt(5))
        picos = np.sort(picos[np.argsort(-prop["prominences"])][:6]) + 2
        if len(picos) < 2:
            raise ValueError("El espectro de calibración no tiene las líneas del α-Fe")

        def modelo_cal(p, cuadratica):
            base, a, b, anchura, prof, r23 = p[:6]
            vel = a * i + b + (p[6] * (i - centro) ** 2 if cuadratica else 0.0)
            rel = np.array([3.0, r23, 1.0, 1.0, r23, 3.0]) / 3.0
            return base * (1 - prof * sum(r * lorentziana(vel, x, anchura) for x, r in zip(LINEAS_ALFA_FE, rel))), vel

        def ajustar_cal(p0, cuadratica):
            inf = [0, -np.inf, -np.inf, 0.05, 0, 0] + ([-np.inf] if cuadratica else [])
            sup = [np.inf, np.inf, np.inf, 2.0, 1, 4] + ([np.inf] if cuadratica else [])
            r = least_squares(lambda p: (modelo_cal(p, cuadratica)[0] - c) / s, p0, bounds=(inf, sup), x_scale="jac")
            return r.x, float(np.sum(r.fun ** 2))

        # Hipótesis: los mínimos de los extremos son las líneas 1-6, 2-5 o 3-4
        mejor = None
        ch_lo, ch_hi = inicio + picos[0], inicio + picos[-1]
        for k in range(3):
            v_lo, v_hi = (LINEAS_ALFA_FE[k], LINEAS_ALFA_FE[5 - k]) if signo > 0 else (LINEAS_ALFA_FE[5 - k], LINEAS_ALFA_FE[k])
            a0 = (v_hi - v_lo) / (ch_hi - ch_lo)
            b0 = v_lo - a0 * ch_lo
            p0 = [np.percentile(c, 90), a0, b0, 0.3, 0.05, 2.0]
            p, chi2 = ajustar_cal(p0, False)
            if mejor is None or chi2 < mejor[1]:
                mejor = (p, chi2, False)
        p, chi2, _ = mejor
        pq, chi2q = ajustar_cal(np.append(p, 0.0), True)
        if chi2 - chi2q > MEJORA_BIC:
            mejor = (pq, chi2q, True)
        p, chi2, cuadratica = mejor
        _, vel = modelo_cal(p, cuadratica)
        velocidades[inicio:fin] = vel
        info["anchura"].append(float(p[3]))
        info["chi2"].append(chi2 / (len(c) - len(p)))
        info["cuadratica"].append(cuadratica)
        # Diferencia máxima entre la recta y la calibración final (efecto de la no linealidad)
        info["desviacion"].append(float(np.max(np.abs(vel - (p[1] * i + p[2])))) if cuadratica else 0.0)
    return velocidades, info


def velocidades_triangulo(n, vmax, pico):
    """Onda triangular ideal: v = vmax en el canal 'pico' y −vmax medio periodo después."""
    i = np.arange(n)
    d = np.abs((i - pico + n / 2) % n - n / 2)    # distancia circular al pico, en canales
    return vmax * (1 - 4 * d / n), ((pico - i) % n) < n / 2


def plegar_por_simetria(cuentas, vmax, pico=None):
    """Con la velocidad máxima conocida: si no se da el canal del pico (punto de plegado), se busca
    el que hace más parecidas las dos ramas. Devuelve velocidades, cuentas, pico y el χ² reducido
    de la diferencia entre ramas (≈ 1 si el plegado es bueno)."""
    n = len(cuentas)
    cuentas = np.asarray(cuentas, dtype=float)

    def diferencia(p):
        v, subida = velocidades_triangulo(n, vmax, p)
        vs, cs = v[subida], cuentas[subida]
        vb, cb = v[~subida], cuentas[~subida]
        ob = np.argsort(vb)
        dentro = (vs > vb[ob][0]) & (vs < vb[ob][-1])
        cb_i = np.interp(vs[dentro], vb[ob], cb[ob])
        return float(np.mean((cs[dentro] - cb_i) ** 2 / (cs[dentro] + cb_i)))

    if pico is None:
        nominal = n / 2 - 0.5
        rejilla = np.arange(nominal - 10, nominal + 10.001, 0.05)
        pico = float(rejilla[np.argmin([diferencia(p) for p in rejilla])])
    v, subida = velocidades_triangulo(n, vmax, pico)
    vp, cp = plegar(cuentas, v, subida)
    return vp, cp, pico, diferencia(pico)


def preparar(ruta, calibracion=None):
    """
    Velocidades, intensidades, su incertidumbre y un dict con lo que se hizo. Con una sola
    columna (cuentas por canal) hace falta una calibración:
      ("alfa_fe", ruta)          espectro de α-Fe por canal medido con el mismo transductor
      ("recoil", ruta)           archivo .cal de Recoil
      ("vmax", vmax, pico|None)  velocidad máxima; pico None = punto de plegado libre
    """
    datos = leer_espectro(ruta)
    info = {}
    if datos.shape[1] == 1:
        cuentas = datos[:, 0]
        n = len(cuentas)
        if calibracion is None:
            raise ValueError("El espectro está por canal: hace falta una calibración de velocidad")
        tipo = calibracion[0]
        if tipo == "alfa_fe":
            ref = leer_espectro(calibracion[1])
            if ref.shape[1] != 1 or len(ref) != n:
                raise ValueError(f"El espectro de α-Fe debe estar por canal y tener {n} canales como el de la muestra")
            vel, info = calibrar_alfa_fe(ref[:, 0])
            info["metodo"] = "alfa_fe"
            v, y = plegar(cuentas, vel, np.arange(n) < n // 2)
        elif tipo == "recoil":
            vel = leer_calibracion_recoil(calibracion[1], n)
            info["metodo"] = "recoil"
            v, y = plegar(cuentas, vel, np.arange(n) < n // 2)
        elif tipo == "vmax":
            v, y, pico, dif = plegar_por_simetria(cuentas, calibracion[1], calibracion[2])
            info = {"metodo": "vmax", "pico": pico, "pico_libre": calibracion[2] is None, "diferencia_ramas": dif}
        else:
            raise ValueError(f"Calibración desconocida: {tipo}")
    else:
        v, y = datos[:, 0], datos[:, 1]
        orden = np.argsort(v)
        v, y = v[orden], y[orden]
        info["metodo"] = "velocidad"
    # Cuentas: error de Poisson. Transmisión ya normalizada: ruido estimado de las diferencias
    # entre puntos vecinos (la señal varía poco de un punto al siguiente)
    if np.all(y > 100) and np.allclose(y, np.round(y)):
        sigma = np.sqrt(y)
    else:
        sigma = np.full_like(y, 1.4826 * np.median(np.abs(np.diff(y) - np.median(np.diff(y)))) / np.sqrt(2))
    return v, y, sigma, info


# ---------------------------------------------------------------- 2. Descomponer

def base(tipo):
    """Tipo sin distribución: 'sextete_dist' → 'sextete'."""
    return tipo.removesuffix("_dist")


def lineas(tipo, p):
    """Posiciones y profundidades relativas de las líneas de un componente."""
    tipo = base(tipo)
    if tipo == "singlete":
        return np.array([p["is"]]), np.array([1.0])
    if tipo == "doblete":
        # razon: profundidad de la línea de la derecha respecto a la de la izquierda (textura,
        # efecto Goldanskii-Karyagin); el área total no depende de ella
        return p["is"] + np.array([-0.5, 0.5]) * p["qs"], np.array([2.0, 2.0 * p["razon"]]) / (1 + p["razon"])
    pos = p["is"] + ISO.coef * p["campo"] + ISO.signo_q * p["qs"] / 2
    return pos, np.choose(ISO.clase, [3.0, p["razon23"], 1.0]) / 3.0


def anchos_gaussianos(tipo, p):
    """Desviación típica gaussiana de cada línea por la distribución (None si no hay): con una
    distribución del QS, ±σ_QS/2 en las dos líneas; con una del campo, cada línea se ensancha
    en proporción a lo que se separa del centro (las exteriores más que las interiores)."""
    if tipo == "doblete_dist":
        return np.full(2, p["sigma_qs"] / 2)
    if tipo == "sextete_dist":
        return np.abs(ISO.coef) * p["sigma_campo"]
    return None


def _voigt(v, centro, gauss, anchura):
    """Lorentziana de anchura total 'anchura' convolucionada con una gaussiana, con la misma área
    que la lorentziana de altura 1: la distribución ensancha la línea sin cambiar su área (las
    áreas siguen en 3:2:1 aunque cada línea se ensanche distinto). Con gauss = 0 es la lorentziana."""
    from scipy.special import voigt_profile

    return voigt_profile(v - centro, gauss, anchura / 2) * np.pi * anchura / 2


def absorcion(v, tipo, p):
    pos, rel = lineas(tipo, p)
    gauss = anchos_gaussianos(tipo, p)
    if gauss is None:
        # Todas las líneas a la vez (matriz puntos × líneas)
        m = p["anchura"] / 2
        return p["profundidad"] * ((m * m / ((v[:, None] - pos[None, :]) ** 2 + m * m)) @ rel)
    return p["profundidad"] * sum(r * _voigt(v, x, g, p["anchura"]) for x, r, g in zip(pos, rel, gauss))


def area(tipo, p):
    """Área de absorción: π·Γ/2 por cada línea de altura 1 (la distribución no la cambia)."""
    _, rel = lineas(tipo, p)
    return p["profundidad"] * np.pi * p["anchura"] / 2 * rel.sum()


def desempaquetar(x, tipos):
    """Vector de parámetros → línea base (base, pendiente) y lista de dicts, uno por componente."""
    base, i, comps = x[:2], 2, []
    for tipo in tipos:
        nombres = PARAMETROS[tipo]
        comps.append(dict(zip(nombres, x[i:i + len(nombres)])))
        i += len(nombres)
    return base, comps


def modelo(v, x, tipos, fija=0.0):
    """Transmisión del modelo; 'fija' es la absorción de componentes que no se ajustan."""
    base, comps = desempaquetar(x, tipos)
    return base[0] * (1 + base[1] * v) * (1 - fija - sum((absorcion(v, t, c) for t, c in zip(tipos, comps)), np.zeros_like(v)))


def limites_vector(tipos, opc):
    inferior = [0.0, -LIMITE_PENDIENTE] + [opc.limites(t, n)[0] for t in tipos for n in PARAMETROS[t]]
    superior = [np.inf, LIMITE_PENDIENTE] + [opc.limites(t, n)[1] for t in tipos for n in PARAMETROS[t]]
    return np.array(inferior), np.array(superior)


def libres_vector(tipos, opc):
    """Qué parámetros se ajustan: todos salvo la pendiente si es un dato conocido."""
    libres = np.ones(2 + sum(len(PARAMETROS[t]) for t in tipos), dtype=bool)
    libres[1] = opc.pendiente is None
    return libres


def ajustar(v, y, sigma, tipos, x0, opc, fija=0.0):
    from scipy.optimize import least_squares

    inferior, superior = limites_vector(tipos, opc)
    libres = libres_vector(tipos, opc)
    x = np.clip(np.array(x0, dtype=float), inferior + 1e-9, superior - 1e-9)
    if opc.pendiente is not None:
        x[1] = opc.pendiente

    # Posición de la razón de asimetría de cada doblete en el vector, para el término a priori
    indices_razon, i = [], 2
    for t in tipos:
        if "razon" in PARAMETROS[t]:
            indices_razon.append(i + PARAMETROS[t].index("razon"))
        i += len(PARAMETROS[t])

    def residuo(xl):
        x[libres] = xl
        datos = (modelo(v, x, tipos, fija) - y) / sigma
        # A priori débil: en un polvo los dobletes son simétricos. Solo desempata cuando los datos
        # no deciden: con cuatro líneas, emparejarlas anidadas o cruzadas da el mismo ajuste si la
        # asimetría es libre, y la cruzada necesita dobletes muy asimétricos
        return np.concatenate([datos, np.log(x[indices_razon]) / SIGMA_LN_RAZON])

    r = least_squares(residuo, x[libres], bounds=(inferior[libres], superior[libres]), x_scale="jac")
    x[libres] = r.x
    return x.copy(), float(np.sum(r.fun[:len(v)] ** 2))


def incertidumbres(v, y, sigma, m, opc):
    """Desviación típica de cada parámetro (0 si es fijo) y de las fracciones de área, a partir de
    la matriz de covarianza (JᵀJ)⁻¹ en la solución. Si el χ² reducido es mayor que 1 (el modelo
    no describe del todo los datos) se escala por él, para no subestimar los errores."""
    libres = np.flatnonzero(libres_vector(m.tipos, opc))
    n = len(v)

    def derivadas(f, x):
        cols = []
        for j in libres:
            h = 1e-6 * max(abs(x[j]), 1e-3)
            xp, xm = x.copy(), x.copy()
            xp[j] += h
            xm[j] -= h
            cols.append((f(xp) - f(xm)) / (2 * h))
        return np.array(cols).T

    jac = derivadas(lambda x: modelo(v, x, m.tipos) / sigma, m.x)
    cov = np.linalg.pinv(jac.T @ jac) * max(1.0, m.chi2 / max(n - len(libres), 1))
    s = np.zeros_like(m.x)
    s[libres] = np.sqrt(np.clip(np.diag(cov), 0, None))

    def fracciones(x):
        _, comps = desempaquetar(x, m.tipos)
        a = np.array([area(t, c) for t, c in zip(m.tipos, comps)])
        return a / a.sum() if a.sum() > 0 else a

    m.sigma = s
    m.fracciones = fracciones(m.x)
    if m.tipos:
        g = derivadas(fracciones, m.x)
        m.sigma_fracciones = np.sqrt(np.clip(np.diag(g @ cov @ g.T), 0, None))
    else:
        m.sigma_fracciones = np.zeros(0)


def minimos(v, residuo, sigma):
    """Velocidad y profundidad (relativa) de los mínimos del residuo, de más a menos profundos."""
    from scipy.signal import find_peaks

    suave = np.convolve(residuo, np.ones(5) / 5, mode="same")
    picos, prop = find_peaks(-suave, prominence=4 * np.median(sigma) / np.sqrt(5))
    orden = np.argsort(-prop["prominences"])
    return [(v[i], -suave[i]) for i in picos[orden][:8]]


def candidatos(v, residuo_rel, sigma_rel, opc):
    """Puntos de partida para un componente nuevo a partir de los mínimos del residuo."""
    mins = minimos(v, residuo_rel, sigma_rel)
    salida = []
    for x, h in mins[:3]:
        salida.append(("singlete", {"is": x, "anchura": ISO.anchura_inicial, "profundidad": max(h, 1e-4)}))
    mins = mins[:6]
    for i, (x1, h1) in enumerate(mins):
        for x2, h2 in mins[i + 1:]:
            sep = abs(x2 - x1)
            h = max(min(h1, h2), 1e-4)
            if 0.2 <= sep <= 4.0:
                salida.append(("doblete", {"is": (x1 + x2) / 2, "qs": sep, "anchura": ISO.anchura_inicial,
                                           "profundidad": h, "razon": h2 / h1 if x2 > x1 else h1 / h2}))
            # Los dos mínimos como las líneas 1 y 6, 2 y 5 o 3 y 4 de un sextete: las exteriores
            # pueden quedar fuera del intervalo de velocidades medido
            for k in (5, 4, 3):
                campo = sep / (2 * ISO.coef[k])
                campo_min, campo_max = opc.limites("sextete", "campo")
                if campo_min <= campo <= campo_max:
                    salida.append(("sextete", {"is": (x1 + x2) / 2, "qs": 0.0, "campo": campo, "anchura": ISO.anchura_inicial,
                                               "profundidad": h, "razon23": 2.0}))
    # Un doblete poco resuelto y una absorción ancha centrada en el mínimo más profundo
    if mins:
        x, h = mins[0]
        salida.append(("doblete", {"is": x, "qs": 0.5, "anchura": ISO.anchura_inicial, "profundidad": max(h / 2, 1e-4), "razon": 1.0}))
        salida.append(("singlete", {"is": x, "anchura": 5 * ISO.anchura_inicial, "profundidad": max(h / 3, 1e-4)}))
    return salida


def en_limite(tipo, p, opc):
    """Un componente con el IS, el QS o la anchura en el límite del intervalo físico no es real:
    está imitando otra cosa (la línea base, ruido en el borde del espectro). La anchura mínima
    dada por el usuario sí se puede alcanzar: es la del equipo."""
    for nombre in ("is", "qs", "anchura", "sigma_qs", "sigma_campo"):
        if nombre not in p:
            continue
        a, b = opc.limites(tipo, nombre)
        margen = 1e-3 * (b - a)
        if p[nombre] > b - margen or (p[nombre] < a + margen and not (nombre == "anchura" and opc.anchura_min)):
            # Una distribución nula es el componente sin distribución: ese ya se probó
            return True
    return False


def preseleccionar(v, y, sigma, m, cands):
    """
    Los PRESELECCION puntos de partida que más prometen, sin ajustarlos: para cada uno, la
    profundidad óptima de su forma (con los demás parámetros en el valor inicial) sale de una
    fórmula cerrada (mínimos cuadrados lineales), y con ella cuánto bajaría el χ².
    """
    resto = y - modelo(v, m.x, m.tipos)
    fondo = m.x[0] * (1 + m.x[1] * v)
    w = 1 / sigma ** 2
    puntuados = []
    for tipo, p in cands:
        forma = fondo * absorcion(v, tipo, dict(p, profundidad=1.0))
        # Añadir el componente resta fondo·h·forma al modelo: h* minimiza |resto + h·forma|²
        num, den = float(np.sum(-resto * forma * w)), float(np.sum(forma * forma * w))
        mejora = num * num / den if den > 0 and num > 0 else 0.0
        puntuados.append((mejora, tipo, p))
    puntuados.sort(key=lambda c: -c[0])
    return [(tipo, p) for _, tipo, p in puntuados[:PRESELECCION]]


def ampliar(v, y, sigma, m, opc):
    """Modelos con un componente más que m: los FINALISTAS mejores."""
    residuo_rel = (y - modelo(v, m.x, m.tipos)) / m.x[0]
    # Ajuste rápido: solo el componente nuevo (y la línea base), con los demás fijos
    _, comps = desempaquetar(m.x, m.tipos)
    fija = sum((absorcion(v, t, c) for t, c in zip(m.tipos, comps)), np.zeros_like(v))
    rapidos = []
    for tipo, p in preseleccionar(v, y, sigma, m, candidatos(v, residuo_rel, sigma / m.x[0], opc)):
        x0 = np.concatenate([m.x[:2], [p[nombre] for nombre in PARAMETROS[tipo]]])
        xa, chi2a = ajustar(v, y, sigma, [tipo], x0, opc, fija)
        rapidos.append((chi2a, tipo, xa))
    rapidos.sort(key=lambda r: r[0])
    # Los FINALISTAS mejores con componentes nuevos distintos: muchos puntos de partida acaban en
    # el mismo componente, y si los finalistas fueran copias el haz no exploraría alternativas
    # (p. ej. emparejar cuatro líneas en dos dobletes anidados en lugar de cruzados)
    finalistas, vistos = [], set()
    for chi2a, tipo, xa in rapidos:
        nuevo = desempaquetar(xa, [tipo])[1][0]
        clave = (tipo, round(float(nuevo["is"]), 1), round(abs(float(nuevo.get("qs", 0))), 1),
                 round(float(nuevo.get("campo", 0))))
        if clave not in vistos:
            vistos.add(clave)
            finalistas.append((chi2a, tipo, xa))
        if len(finalistas) == FINALISTAS:
            break
    # Ajuste completo, todos los componentes a la vez, de los mejores
    hijos = []
    for _, tipo, xa in finalistas:
        nuevos = m.tipos + [tipo]
        xc, chi2c = ajustar(v, y, sigma, nuevos, np.concatenate([xa[:2], m.x[2:], xa[2:]]), opc)
        if en_limite(tipo, desempaquetar(xc, nuevos)[1][-1], opc):
            continue
        hijos.append(nuevo_modelo(nuevos, xc, chi2c, len(v)))
        # La versión con distribución del mismo componente, partiendo de su ajuste: el BIC
        # decide si el parámetro de más merece la pena
        if tipo in ("doblete", "sextete"):
            con_dist = tipo + "_dist"
            nuevo = desempaquetar(xc, nuevos)[1][-1]
            sigma_ = next(n for n in PARAMETROS[con_dist] if n.startswith("sigma_"))
            nuevo[sigma_] = SIGMA_INICIAL[sigma_]
            tipos_d = m.tipos + [con_dist]
            x0 = np.concatenate([xc[:-len(PARAMETROS[tipo])], [nuevo[n] for n in PARAMETROS[con_dist]]])
            xd, chi2d = ajustar(v, y, sigma, tipos_d, x0, opc)
            if not en_limite(con_dist, desempaquetar(xd, tipos_d)[1][-1], opc):
                hijos.append(nuevo_modelo(tipos_d, xd, chi2d, len(v)))
    return hijos


def penalizacion(tipos, x):
    """Término a priori de la asimetría de los dobletes (el mismo que en ajustar), para que el
    BIC compare descomposiciones que ajustan igual los datos."""
    _, comps = desempaquetar(x, tipos)
    return float(sum((np.log(c["razon"]) / SIGMA_LN_RAZON) ** 2 for c in comps if "razon" in c))


def nuevo_modelo(tipos, x, chi2, n):
    return Modelo(tipos, x, chi2, chi2 + penalizacion(tipos, x) + len(x) * np.log(n))


def reemparejar(v, y, sigma, m, opc):
    """
    Con dos dobletes, sus cuatro líneas se pueden emparejar de tres maneras (anidadas, cruzadas
    o una dentro de otra) que ajustan igual de bien si la asimetría es libre. La búsqueda llega
    a una según por dónde empezó: aquí se prueban las otras dos, y decide el BIC con el término
    a priori de simetría.
    """
    _, comps = desempaquetar(m.x, m.tipos)
    dobletes = [i for i, t in enumerate(m.tipos) if t == "doblete"]
    salida = []
    for a_ in range(len(dobletes)):
        for b_ in range(a_ + 1, len(dobletes)):
            i, j = dobletes[a_], dobletes[b_]
            lineas_ = sorted(float(c["is"]) + sg * abs(float(c["qs"])) / 2 for c in (comps[i], comps[j]) for sg in (-1, 1))
            l1, l2, l3, l4 = lineas_
            actual = {tuple(sorted(round(float(c["is"]) + sg * abs(float(c["qs"])) / 2, 6) for sg in (-1, 1)))
                      for c in (comps[i], comps[j])}
            for (p1, p2), (p3, p4) in (((l1, l2), (l3, l4)), ((l1, l3), (l2, l4)), ((l1, l4), (l2, l3))):
                if {(round(p1, 6), round(p2, 6)), (round(p3, 6), round(p4, 6))} == actual:
                    continue   # el emparejamiento que ya tiene
                x = m.x.copy()
                for k, (u, w) in zip((i, j), ((p1, p2), (p3, p4))):
                    inicio = 2 + sum(len(PARAMETROS[t]) for t in m.tipos[:k])
                    nuevo = dict(comps[k], **{"is": (u + w) / 2, "qs": w - u, "razon": 1.0})
                    x[inicio:inicio + len(PARAMETROS["doblete"])] = [nuevo[n] for n in PARAMETROS["doblete"]]
                xr, chi2r = ajustar(v, y, sigma, m.tipos, x, opc)
                salida.append(nuevo_modelo(m.tipos, xr, chi2r, len(v)))
    return salida


def firma(m):
    """Para reconocer descomposiciones equivalentes (mismos componentes, en otro orden; con o sin
    distribución cuentan como el mismo componente: la tabla del mejor ya dice si la tiene)."""
    _, comps = desempaquetar(m.x, m.tipos)
    return tuple(sorted((base(t), round(float(c["is"]), 1), round(abs(float(c.get("qs", 0))), 1), round(float(c.get("campo", 0))))
                        for t, c in zip(m.tipos, comps)))


def descomponer(v, y, sigma, opc=None):
    """
    Búsqueda en haz: en cada paso se añade un componente a los HAZ mejores modelos del paso
    anterior y se conservan los HAZ mejores resultados. Añadir componentes de uno en uno y
    quedarse solo con el mejor falla cuando el primer componente mezcla líneas de dos fases
    (un sextete que usa las de un doblete); con varios caminos abiertos se recupera.
    Se para cuando el BIC deja de mejorar o lo que queda es ruido.

    Devuelve el mejor modelo y las alternativas: otras descomposiciones distintas cuyo BIC está
    a menos de MEJORA_BIC del mejor (los datos no permiten decidir entre ellas).
    """
    opc = opc or Opciones()
    n = len(v)
    x = np.array([np.percentile(y, 90), opc.pendiente or 0.0])
    x, chi2 = ajustar(v, y, sigma, [], x, opc)
    mejor = Modelo([], x, chi2, chi2 + len(x) * np.log(n))
    todos = [mejor]

    def es_ruido(m):
        # χ² reducido dentro de 3 desviaciones de 1: no hay más componentes que buscar
        libres = n - len(m.x)
        return m.chi2 / libres < 1 + 3 * np.sqrt(2 / libres)

    haz = [mejor]
    for _ in range(MAX_COMPONENTES):
        if es_ruido(mejor):
            break
        hijos = [h for m in haz for h in ampliar(v, y, sigma, m, opc)]
        if not hijos:
            break
        hijos += reemparejar(v, y, sigma, min(hijos, key=lambda m: m.bic), opc)
        todos += hijos
        hijos.sort(key=lambda m: m.bic)
        if mejor.bic - hijos[0].bic < MEJORA_BIC:
            break
        mejor = hijos[0]
        # Los HAZ mejores con firmas distintas: un componente con y sin distribución es el mismo
        # camino y no debe ocupar dos plazas del haz
        haz, firmas = [], set()
        for h in hijos:
            if firma(h) not in firmas:
                firmas.add(firma(h))
                haz.append(h)
            if len(haz) == HAZ:
                break

    alternativas, vistas = [], {firma(mejor)}
    for m in sorted(todos, key=lambda m: m.bic):
        if m.tipos and abs(m.bic - mejor.bic) < MEJORA_BIC and firma(m) not in vistas:
            vistas.add(firma(m))
            alternativas.append(m)
    return mejor, alternativas[:MAX_ALTERNATIVAS]


# ---------------------------------------------------------------- 3. Verificar

def elementos_de(formula):
    """Elementos de una fórmula química o lista ('Fe2O3', 'C34H32FeN4O4', 'Fe, O, C')."""
    return set(re.findall(r"[A-Z][a-z]?", formula or ""))


def valor_incertidumbre(texto):
    """'0.37(2)' → (0.37, 0.02); '51.7(5)' → (51.7, 0.5); '33.0' → (33.0, None)."""
    m = re.fullmatch(r"([-+]?\d*\.?\d+)(?:\((\d+)\))?", texto.strip())
    if not m:
        raise ValueError(f"valor no válido: {texto!r}")
    valor = float(m.group(1))
    if m.group(2) is None:
        return valor, None
    decimales = len(m.group(1).split(".")[1]) if "." in m.group(1) else 0
    return valor, int(m.group(2)) * 10.0 ** -decimales


def leer_datos_fisicos(carpeta):
    """Temperatura de Debye (DebyeMateriales.txt) y orden magnético (MagnetismoMateriales.txt)
    de los materiales de Nexus, para pasar las huellas a otra temperatura."""
    debye, magnetismo = {}, {}
    for nombre, destino in (("DebyeMateriales.txt", debye), ("MagnetismoMateriales.txt", magnetismo)):
        try:
            with open(os.path.join(carpeta, nombre), encoding="utf-8") as f:
                for linea in f:
                    linea = linea.split("#", 1)[0].strip()
                    if "=" not in linea:
                        continue
                    clave, valor = (s.strip() for s in linea.split("=", 1))
                    if destino is debye:
                        destino[clave] = float(valor)
                    else:
                        spin, orden, _, tipo = valor.split(";")[:4]
                        destino[clave] = (leer_spin(spin), float(orden))
        except (FileNotFoundError, ValueError):
            continue
    return debye, magnetismo


def leer_huellas(rutas, carpeta_datos=None):
    """
    Huellas de los materiales, una por línea:
        nombre = material_nexus ; isotopo ; sitio | sitio ... [; fórmula [; opciones]]
    Cada sitio: 'singlete IS', 'doblete IS QS' o 'sextete IS 2ε B', con la incertidumbre de cada
    valor opcional entre paréntesis (0.37(2) = 0.37 ± 0.02) y el peso del sitio opcional
    (@1, @2: razón de áreas entre los sitios del material). Opciones (separadas por espacios):
        T=295          temperatura de los valores (K; por defecto, ambiente)
        validez=4-260  intervalo de temperaturas en que vale la huella (K)
        debye=420      temperatura de Debye (K), para el Doppler de segundo orden
        densidad=4.1   densidad (g/cm³): con la fórmula, permite refinar con Nexus un material
                       que no está en su biblioteca
        spin=5/2 orden=956   orden magnético (campo medio), para el campo a otra temperatura
        kuzmin=0.35,4  la imanación con la fórmula de Kuz'min (parámetros s y p) en lugar del
                       campo medio: describe mejor la bajada a baja temperatura (ondas de espín)
    Sin debye, spin u orden se usan los de DebyeMateriales.txt y MagnetismoMateriales.txt del
    material de Nexus. Sin fórmula, el material no se puede descartar por elementos.
    """
    debye, magnetismo = leer_datos_fisicos(carpeta_datos) if carpeta_datos else ({}, {})
    materiales = []
    for ruta in rutas:
        try:
            with open(ruta, encoding="utf-8") as f:
                texto = f.readlines()
        except FileNotFoundError:
            continue
        for linea in texto:
            linea = linea.split("#", 1)[0].strip()
            if not linea or "=" not in linea:
                continue
            nombre, resto = (s.strip() for s in linea.split("=", 1))
            campos = [s.strip() for s in resto.split(";")]
            if len(campos) < 3:
                continue
            sitios = []
            for sitio in campos[2].split("|"):
                partes = sitio.split()
                peso = None
                if partes and partes[-1].startswith("@"):
                    peso = float(partes.pop()[1:])
                tipo = partes[0]
                nombres = {"singlete": ["is"], "doblete": ["is", "qs"], "sextete": ["is", "qs", "campo"]}[tipo]
                p, s = {}, {}
                for clave, texto_valor in zip(nombres, partes[1:]):
                    p[clave], s[clave] = valor_incertidumbre(texto_valor)
                sitios.append({"tipo": tipo, "p": p, "s": s, "peso": peso})
            formula = campos[3] if len(campos) > 3 and campos[3] else None
            opciones = dict(o.split("=", 1) for o in campos[4].split()) if len(campos) > 4 else {}
            nexus = campos[0]
            validez = tuple(float(x) for x in opciones["validez"].split("-")) if "validez" in opciones else (0.0, np.inf)
            orden = None
            if "orden" in opciones:
                orden = (leer_spin(opciones.get("spin", "1")), float(opciones["orden"]))
            elif nexus in magnetismo and magnetismo[nexus][0] > 0:
                orden = magnetismo[nexus]
            kuzmin = tuple(float(x) for x in opciones["kuzmin"].split(",")) if "kuzmin" in opciones else None
            materiales.append({
                "nombre": nombre, "nexus": nexus, "isotopo": campos[1], "sitios": sitios, "kuzmin": kuzmin,
                "elementos": elementos_de(formula) if formula else None,
                "t_ref": float(opciones.get("T", TEMPERATURA_AMBIENTE)), "validez": validez,
                "debye": float(opciones["debye"]) if "debye" in opciones else debye.get(nexus, DEBYE_DEFECTO),
                "orden": orden,
                "formula": formula,
                "densidad": float(opciones["densidad"]) if "densidad" in opciones else None,
            })
    return materiales


@lru_cache(maxsize=4096)
def _sod(temperatura, debye):
    return doppler_segundo_orden(temperatura, debye, ISO.masa)


@lru_cache(maxsize=4096)
def _iman(temperatura, temperatura_orden, spin, kuzmin=None):
    if kuzmin is not None:
        return imanacion_kuzmin(temperatura, temperatura_orden, *kuzmin)
    return imanacion_reducida(temperatura, temperatura_orden, spin)


def sitios_a_temperatura(m, temperatura):
    """
    Los sitios del material m a la temperatura dada, o None si la huella no vale a esa
    temperatura (fuera de su validez, o por encima de la temperatura de orden: el sextete deja
    de serlo). El IS cambia con el Doppler de segundo orden (Debye) y el campo hiperfino con la
    imanación de campo medio (Brillouin) o, si la huella lo pide, con la fórmula de Kuz'min; el
    QS se toma constante.
    """
    a, b = m["validez"]
    if not a <= temperatura <= b:
        return None
    dis = _sod(round(temperatura, 3), m["debye"]) - _sod(m["t_ref"], m["debye"])
    factor = 1.0
    if m["orden"] is not None and any(s["tipo"] == "sextete" for s in m["sitios"]):
        spin, t_orden = m["orden"]
        ref = _iman(m["t_ref"], t_orden, spin, m.get("kuzmin"))
        ahora = _iman(round(temperatura, 3), t_orden, spin, m.get("kuzmin"))
        if ahora <= 0 or ref <= 0:
            return None
        factor = ahora / ref
    salida = []
    for s in m["sitios"]:
        p = dict(s["p"], **{"is": s["p"]["is"] + dis})
        if "campo" in p:
            p["campo"] *= factor
        salida.append(dict(s, p=p))
    return salida


def filas(tipo, c, s, sitio):
    """
    Observables para comparar un componente (parámetros c, incertidumbres s, medidos) con un
    sitio de una huella: filas (medido, σ medida, referencia, σ huella, 1 si lleva δ, 1 si
    escala con k), o None si los tipos no son compatibles. Un singlete y un doblete poco
    desdoblado se confunden: se comparan como dobletes (el singlete con QS = 0 ±
    sigma_qs_singlete()); entre dos singletes solo cuenta el IS. La incertidumbre de la huella es
    la suya si la tiene, o la de SIGMA_HUELLA.
    """
    tipo, tipo_sitio, ref, sref = base(tipo), sitio["tipo"], sitio["p"], sitio["s"]
    if (tipo == "sextete") != (tipo_sitio == "sextete"):
        return None

    def sh(nombre):
        return sref.get(nombre) or SIGMA_HUELLA[nombre]

    f = [(c["is"], s["is"], ref["is"], sh("is"), 1.0, 1.0)]
    if tipo == "sextete":
        f += [(c["qs"], s["qs"], ref["qs"], sh("qs"), 0.0, 1.0),
              (c["campo"], s["campo"], ref["campo"], sh("campo"), 0.0, 1.0)]
    elif not (tipo == "singlete" and tipo_sitio == "singlete"):
        qs, sqs = (abs(c["qs"]), s["qs"]) if tipo == "doblete" else (0.0, sigma_qs_singlete())
        sqs_ref = np.hypot(sh("qs"), sigma_qs_singlete() if tipo_sitio == "singlete" else 0.0)
        f.append((qs, sqs, abs(ref.get("qs", 0.0)), sqs_ref, 0.0, 1.0))
    return f


def filas_areas(mapeo, sitios, fracciones, sigma_fracciones):
    """Razón de áreas entre los sitios de un material con pesos (@): la parte de cada sitio en el
    área del material frente a la de la huella. Una fila menos que sitios (las partes suman 1)."""
    if len(mapeo) < 2 or any(sitios[k]["peso"] is None for _, k in mapeo):
        return []
    total = sum(fracciones[i] for i, _ in mapeo)
    pesos = sum(sitios[k]["peso"] for _, k in mapeo)
    if total <= 0:
        return []
    return [(fracciones[i] / total, sigma_fracciones[i] / total, sitios[k]["peso"] / pesos, SIGMA_AREA, 0.0, 0.0)
            for i, k in mapeo[:-1]]


def ajustar_escala(f, opc):
    """
    k y δ que mejor llevan los valores medidos a los de las huellas: (k·)medido + δ ≈ huella, por
    mínimos cuadrados ponderados (lineal en k y δ; los pesos dependen de k y se itera), dentro
    de sus intervalos. Los que se conocen quedan fijos. Las filas de áreas no dependen de k ni
    de δ. Devuelve k, σk, δ, σδ, χ², filas libres (sin restar los parámetros ajustados) y el χ²
    de cada fila.
    """
    o, so, r, sh, fd, fe = np.array(f, dtype=float).T
    k_libre, d_libre = opc.escala_libre, opc.referencia_is is None
    k = float(np.clip(1.0, *opc.escala))
    d = 0.0 if d_libre else opc.referencia_is
    sk = sd = 0.0

    def factor(k):
        return fe * k + (1 - fe)

    def resolver(k, d, k_l, d_l):
        w = 1 / (factor(k) ** 2 * so ** 2 + sh ** 2)
        cols, y = [], r - (1 - fe) * o - (0 if k_l else k * fe * o) - (0 if d_l else d * fd)
        if k_l:
            cols.append(fe * o)
        if d_l:
            cols.append(fd)
        if not cols:
            return k, d, 0.0, 0.0
        a = np.column_stack(cols)
        m = (a.T * w) @ a
        sol = np.linalg.lstsq(m, (a.T * w) @ y, rcond=None)[0]
        cov = np.linalg.pinv(m)
        j, sk_, sd_ = 0, 0.0, 0.0
        if k_l:
            k, sk_ = float(sol[0]), float(np.sqrt(max(cov[0, 0], 0)))
            j = 1
        if d_l:
            d, sd_ = float(sol[j]), float(np.sqrt(max(cov[j, j], 0)))
        return k, d, sk_, sd_

    for _ in range(4):
        k, d, sk, sd = resolver(k, d, k_libre, d_libre)
        if k_libre and not opc.escala[0] <= k <= opc.escala[1]:
            k = float(np.clip(k, *opc.escala))
            _, d, _, sd = resolver(k, d, False, d_libre)
        if d_libre:
            d = float(np.clip(d, -LIMITE_REFERENCIA, LIMITE_REFERENCIA))
    chi2_filas = (factor(k) * o + d * fd - r) ** 2 / (factor(k) ** 2 * so ** 2 + sh ** 2)
    return k, sk, d, sd, float(chi2_filas.sum()), len(o), chi2_filas


def libres_ajustados(opc):
    """Datos experimentales que se ajustan en cada hipótesis (restan grados de libertad)."""
    return int(opc.escala_libre) + int(opc.referencia_is is None) + int(opc.temperatura is None)


def hipotesis(tipos, comps, sigmas, fracciones, sigma_fracciones, materiales, opc):
    """
    Todas las hipótesis: conjuntos de materiales con cada uno de sus sitios asignado a un
    componente distinto de tipo compatible (los componentes que sobran quedan sin explicar).
    Cada una se prueba ajustando k, δ y la temperatura si son libres. Devuelve las válidas, de
    la mejor a la peor: primero las que se pueden confirmar (con grados de libertad), luego las
    que explican más componentes importantes y luego las más probables.
    """
    from scipy.optimize import minimize_scalar
    from scipy.stats import chi2 as distribucion

    n = len(tipos)
    importantes = {i for i in range(n) if fracciones[i] >= AREA_MINIMA}
    menos = libres_ajustados(opc)

    def mapeos(m, usados):
        """Asignaciones de los sitios del material m a componentes no usados: [(componente, sitio)]."""
        def rec(k, actual):
            if k == len(m["sitios"]):
                yield list(actual)
                return
            for i in range(n):
                if i in usados or any(i == a[0] for a in actual):
                    continue
                if filas(tipos[i], comps[i], sigmas[i], m["sitios"][k]) is not None:
                    actual.append((i, k))
                    yield from rec(k + 1, actual)
                    actual.pop()
        yield from rec(0, [])

    def evaluar_en(elegidos, temperatura):
        """La hipótesis a una temperatura: dict con el ajuste, o None si alguna huella no vale ahí."""
        todas, origen = [], []
        for m, mapeo in elegidos:
            sitios = sitios_a_temperatura(m, temperatura)
            if sitios is None:
                return None
            for i, k in mapeo:
                f = filas(tipos[i], comps[i], sigmas[i], sitios[k])
                todas += f
                origen += [i] * len(f)
            areas = filas_areas(mapeo, sitios, fracciones, sigma_fracciones)
            todas += areas
            origen += [-1] * len(areas)
        k, sk, d, sd, chi2, nfilas, chi2_filas = ajustar_escala(todas, opc)
        return {"temperatura": temperatura, "escala": k, "sigma_escala": sk, "referencia": d,
                "sigma_referencia": sd, "chi2": chi2, "gl": nfilas - menos,
                "chi2_filas": chi2_filas, "origen": np.array(origen)}

    def evaluar(elegidos):
        if opc.temperatura is not None:
            r = evaluar_en(elegidos, opc.temperatura)
        else:
            # Temperatura libre: rejilla y luego ajuste fino alrededor del mejor punto (en log T)
            puntos = [r for r in (evaluar_en(elegidos, t) for t in TEMPERATURAS_LIBRE) if r is not None]
            if not puntos:
                return None
            r = min(puntos, key=lambda p: p["chi2"])
            j = list(TEMPERATURAS_LIBRE).index(r["temperatura"])
            lo, hi = TEMPERATURAS_LIBRE[max(j - 1, 0)], TEMPERATURAS_LIBRE[min(j + 1, len(TEMPERATURAS_LIBRE) - 1)]
            if hi > lo:
                fino = minimize_scalar(lambda lt: (lambda p: p["chi2"] if p else np.inf)(evaluar_en(elegidos, np.exp(lt))),
                                       bounds=(np.log(lo), np.log(hi)), method="bounded", options={"xatol": 1e-3})
                rf = evaluar_en(elegidos, float(np.exp(fino.x)))
                if rf is not None and rf["chi2"] < r["chi2"]:
                    r = rf
        if r is None:
            return None
        asignacion = {}
        for m, mapeo in elegidos:
            for i, k in mapeo:
                filas_i = r["origen"] == i
                prob = float(distribucion.sf(r["chi2_filas"][filas_i].sum(), int(filas_i.sum())))
                asignacion[i] = (m["nombre"], k + 1, m["nexus"], prob)
        gl = r["gl"]
        prob = float(distribucion.sf(r["chi2"], gl)) if gl > 0 else None
        valida = prob >= PROBABILIDAD_MINIMA if gl > 0 else r["chi2"] < CHI2_INDETERMINADA
        return {"materiales": [m["nombre"] for m, _ in elegidos], "asignacion": asignacion,
                "escala": r["escala"], "sigma_escala": r["sigma_escala"], "referencia": r["referencia"],
                "sigma_referencia": r["sigma_referencia"], "temperatura": r["temperatura"],
                "chi2": r["chi2"], "gl": gl, "probabilidad": prob, "valida": valida,
                "explicados": len(importantes & set(asignacion))}

    resultados = []

    def rec_materiales(j, usados, elegidos):
        if j == len(materiales):
            if elegidos:
                h = evaluar(elegidos)
                if h is not None:
                    resultados.append(h)
            return
        rec_materiales(j + 1, usados, elegidos)
        for mapeo in mapeos(materiales[j], usados):
            rec_materiales(j + 1, usados | {i for i, _ in mapeo}, elegidos + [(materiales[j], mapeo)])

    rec_materiales(0, set(), [])
    validas = [h for h in resultados if h["valida"]]
    validas.sort(key=lambda h: (h["gl"] > 0, h["explicados"], h["probabilidad"] or 0.0, -len(h["materiales"])),
                 reverse=True)
    for h in validas:
        h["veredicto"], h["confianza"] = veredicto(h, len(importantes), opc)
    return validas[:MAX_HIPOTESIS]


def veredicto(h, importantes, opc):
    """'si' si explica todos los componentes importantes, 'parcial' si algunos, 'indeterminado'
    si no hay grados de libertad para confirmarla. La confianza: 'alta' con la escala, la
    referencia y la temperatura conocidas, 'media' con alguna libre y al menos 2 grados de
    libertad, 'baja' con 1."""
    if h["gl"] <= 0:
        return "indeterminado", "indeterminada"
    v = "si" if h["explicados"] == importantes else "parcial"
    if libres_ajustados(opc) == 0:
        return v, "alta"
    return v, "media" if h["gl"] >= 2 else "baja"


def verificar(m, materiales, opc, isotopo="Fe57"):
    """Compara el modelo con la biblioteca (materiales del isótopo y, si se da la fórmula,
    solo los que no tienen elementos ajenos a la muestra)."""
    materiales = [mat for mat in materiales if mat["isotopo"] == isotopo]
    if opc.elementos is not None:
        compatibles = [mat for mat in materiales if mat["elementos"] is None or mat["elementos"] <= opc.elementos]
        m.descartados = len(materiales) - len(compatibles)
        materiales = compatibles
    _, comps = desempaquetar(m.x, m.tipos)
    _, sig = desempaquetar(m.sigma, m.tipos)
    m.hipotesis = hipotesis(m.tipos, comps, sig, m.fracciones, m.sigma_fracciones, materiales, opc)
    if m.hipotesis:
        m.veredicto, m.confianza = m.hipotesis[0]["veredicto"], m.hipotesis[0]["confianza"]
    else:
        m.veredicto, m.confianza = "no", ""
    return materiales


# ---------------------------------------------------------------- Comando

def opciones_desde_args(args):
    return Opciones(anchura_min=args.anchura_min, pendiente=args.pendiente,
                    referencia_is=None if args.referencia_is_libre else args.referencia_is,
                    escala=(args.escala_min, args.escala_max),
                    elementos=elementos_de(args.formula) if args.formula else None,
                    temperatura=None if args.temperatura_libre else args.temperatura)


def calibracion_desde_args(args):
    if args.calibracion_alfa_fe:
        return ("alfa_fe", args.calibracion_alfa_fe)
    if args.calibracion:
        return ("recoil", args.calibracion)
    if args.velocidad_max is not None:
        return ("vmax", args.velocidad_max, args.plegado)
    return None


def configurar(args):
    """Lo común a "verificar" y "refinar": el isótopo, los datos experimentales, la calibración y
    la carpeta con los datos de los materiales (por defecto, la de las huellas de la aplicación).

    Una calibración con α-Fe fija la escala de velocidad. Con ⁵⁷Fe fija también la referencia
    del IS (el α-Fe); con otro isótopo no: el cero de la calibración es el del α-Fe medido con
    la fuente de ⁵⁷Co, y el IS de ese isótopo va respecto a su propio patrón (CaSnO3 para ¹¹⁹Sn).
    """
    carpeta = args.carpeta_datos or os.path.dirname(os.path.abspath(args.huellas[0]))
    try:
        usar_isotopo(cargar_isotopo(args.isotopo, carpeta))
    except (ValueError, OSError) as e:
        raise SystemExit(f"{args.isotopo}: {e}")
    opc = opciones_desde_args(args)
    calibracion = calibracion_desde_args(args)
    if calibracion and calibracion[0] in ("alfa_fe", "recoil"):
        opc.escala = (1.0, 1.0)
        if args.isotopo == "Fe57":
            opc.referencia_is = 0.0
    if not 0 < opc.escala[0] <= opc.escala[1]:
        raise SystemExit("el intervalo de la escala de velocidad no es válido")
    return opc, calibracion, carpeta


def comando_verificar(args):
    import time

    inicio = time.perf_counter()
    opc, calibracion, carpeta = configurar(args)
    v, y, sigma, info = preparar(args.archivo, calibracion)
    mejor, alternativas = descomponer(v, y, sigma, opc)
    materiales = leer_huellas(args.huellas, carpeta)
    modelos = [mejor] + alternativas
    for m in modelos:
        incertidumbres(v, y, sigma, m, opc)
        usados = verificar(m, materiales, opc, args.isotopo)

    # Tabla: velocidad (la medida: sin la escala k) y, por modelo, los datos y el ajuste
    # normalizados por su línea base y la transmisión de cada componente
    columnas, nombres = [v], ["velocidad"]
    for k, m in enumerate(modelos, start=1):
        linea_base, comps = desempaquetar(m.x, m.tipos)
        fondo = linea_base[0] * (1 + linea_base[1] * v)
        columnas += [y / fondo, modelo(v, m.x, m.tipos) / fondo]
        columnas += [1 - absorcion(v, t, c) for t, c in zip(m.tipos, comps)]
        nombres += [f"datos{k}", f"ajuste{k}"] + [f"m{k}c{i + 1}" for i in range(len(m.tipos))]
    np.savetxt(args.salida_datos, np.column_stack(columnas), fmt="%.8g", header=" ".join(nombres), comments="")

    avisos = []
    if (opc.escala_libre or opc.referencia_is is None) and opc.elementos is None:
        avisos.append("Sin calibración completa: indique la fórmula química de la muestra para descartar materiales.")
    if info.get("metodo") == "recoil":
        avisos.append("La calibración de Recoil se aplica sin su corrección por spline: "
                      "con el espectro de α-Fe la calibración es más precisa.")
    if info.get("metodo") == "vmax" and info["diferencia_ramas"] > 1.5:
        avisos.append(f"Las dos mitades del espectro no coinciden bien al plegar (χ² {info['diferencia_ramas']:.2f}): "
                      "revise la velocidad máxima o el punto de plegado.")

    def fmt(valor, sigma_, decimales):
        return f"{valor:.{decimales}f};{sigma_:.{decimales}f}"

    with open(args.salida_informe, "w", encoding="utf-8") as f:
        f.write(f"veredicto={mejor.veredicto}\n")
        f.write(f"puntos={len(v)}\n")
        f.write(f"velocidad_min={v.min():.4f}\nvelocidad_max={v.max():.4f}\n")
        f.write(f"materiales={len(usados)}\n")
        f.write(f"descartados_formula={mejor.descartados}\n")
        # Velocidad de las líneas exteriores del sextete por tesla: con ella se calcula qué campos
        # caben en el intervalo medido
        f.write(f"linea_exterior={float(np.max(np.abs(ISO.coef))):.6f}\n")
        f.write(f"calibracion={info['metodo']}\n")
        if info["metodo"] == "alfa_fe":
            f.write(f"calibracion_anchura={np.mean(info['anchura']):.4f}\n")
            f.write(f"calibracion_chi2={max(info['chi2']):.3f}\n")
            f.write(f"calibracion_no_lineal={max(info['desviacion']):.4f}\n")
        if info["metodo"] == "vmax":
            f.write(f"plegado={info['pico']:.2f};{'libre' if info['pico_libre'] else 'fijo'}\n")
        f.write(f"escala={opc.escala[0]:.4f};{opc.escala[1]:.4f}\n")
        f.write(f"referencia_is={'' if opc.referencia_is is None else f'{opc.referencia_is:.4f}'};"
                f"{'libre' if opc.referencia_is is None else 'fija'}\n")
        f.write(f"pendiente={mejor.x[1]:.5f};{'libre' if opc.pendiente is None else 'fija'}\n")
        f.write(f"temperatura={'' if opc.temperatura is None else f'{opc.temperatura:.1f}'};"
                f"{'libre' if opc.temperatura is None else 'fija'}\n")
        for a in avisos:
            f.write(f"aviso={a}\n")
        # modelo=k;BIC respecto al mejor;χ² reducido;veredicto;confianza
        # componente=k;tipo;IS;σ;QS;σ;B;σ;anchura;σ;fracción;σ;distribución;σ   (valores medidos: sin k ni δ;
        #   distribución: desviación típica gaussiana del QS o del campo, vacía si no hay)
        # hipotesis=k;h;veredicto;confianza;probabilidad;gl;escala;σ;referencia;σ;materiales (separados por +);temperatura
        # asignacion=k;h;componente (desde 1);material;sitio;material_nexus;probabilidad
        for k, m in enumerate(modelos, start=1):
            f.write(f"modelo={k};{m.bic - mejor.bic:.2f};{m.chi2 / max(len(v) - len(m.x), 1):.4f};"
                    f"{m.veredicto};{m.confianza}\n")
            _, comps = desempaquetar(m.x, m.tipos)
            _, sig = desempaquetar(m.sigma, m.tipos)
            for i, (t, c, s) in enumerate(zip(m.tipos, comps, sig)):
                qs = fmt(abs(c["qs"]) if base(t) == "doblete" else c["qs"], s["qs"], 4) if "qs" in c else ";"
                campo = fmt(c["campo"], s["campo"], 3) if "campo" in c else ";"
                nombre_dist = next((n for n in c if n.startswith("sigma_")), None)
                dist = fmt(c[nombre_dist], s[nombre_dist], 4) if nombre_dist else ";"
                f.write(f"componente={k};{t};{fmt(c['is'], s['is'], 4)};{qs};{campo};"
                        f"{fmt(c['anchura'], s['anchura'], 4)};{fmt(m.fracciones[i], m.sigma_fracciones[i], 4)};{dist}\n")
            for h, hip in enumerate(m.hipotesis, start=1):
                prob = "" if hip["probabilidad"] is None else f"{hip['probabilidad']:.4f}"
                f.write(f"hipotesis={k};{h};{hip['veredicto']};{hip['confianza']};{prob};{hip['gl']};"
                        f"{fmt(hip['escala'], hip['sigma_escala'], 4)};{fmt(hip['referencia'], hip['sigma_referencia'], 4)};"
                        f"{'+'.join(hip['materiales'])};{hip['temperatura']:.1f}\n")
                for i, (nombre, sitio, nexus, p) in sorted(hip["asignacion"].items()):
                    f.write(f"asignacion={k};{h};{i + 1};{nombre};{sitio};{nexus};{p:.4f}\n")
    print(f"Verificación: {mejor.veredicto}"
          f"{' (' + mejor.confianza + ')' if mejor.confianza else ''}, {len(mejor.tipos)} componente(s), "
          f"{len(mejor.hipotesis)} hipótesis, {len(alternativas)} alternativa(s), {time.perf_counter() - inicio:.2f} s")

# analisis.py
# Verificación de un espectro experimental de Fe57 (subcomando "verificar" de moss_engine).
#
# En lugar de recorrer materiales y parámetros con Nexus (muy costoso), el espectro se
# descompone en componentes (singletes, dobletes y sextetes) con un ajuste analítico de
# lorentzianas en la aproximación de absorbente delgado, que tarda milisegundos, y los
# parámetros hiperfinos obtenidos (IS, QS, B) se comparan con las "huellas" de los materiales
# de la biblioteca (HuellasMateriales.txt y las que añade el usuario).
#
# Pasos:
#   1. Preparar: leer el archivo; si es por canal, calibrar con un .cal de Recoil y plegar.
#   2. Descomponer: añadir componentes uno a uno mientras el criterio BIC mejore.
#   3. Verificar: asignar cada componente a un sitio de algún material de la biblioteca.
import re

import numpy as np

# Posiciones de las líneas del α-Fe a temperatura ambiente (33.0 T, mm/s): las del sextete
# escalan con el campo. Son las que usa la calibración, así que el IS sale respecto al α-Fe.
CAMPO_ALFA_FE = 33.0
LINEAS_ALFA_FE = np.array([-5.3123, -3.0760, -0.8397, 0.8397, 3.0760, 5.3123])
# Desplazamiento cuadrupolar en el sextete: las líneas 1 y 6 se mueven +ε y las 2-5, -ε (2ε = QS)
SIGNO_CUADRUPOLO = np.array([1, -1, -1, -1, -1, 1])

# Tolerancias de la comparación con las huellas
TOL_IS = 0.10     # mm/s
TOL_QS = 0.15     # mm/s (desdoblamiento del doblete o 2ε del sextete)
TOL_CAMPO = 1.5   # T
AREA_MINIMA = 0.03   # componentes con menos área relativa no cuentan en el veredicto

MAX_COMPONENTES = 3
MEJORA_BIC = 10.0    # un componente nuevo se acepta solo si baja el BIC al menos esto
FINALISTAS = 3       # puntos de partida que pasan del ajuste rápido (solo el componente nuevo) al completo
HAZ = 3              # modelos que se siguen ampliando en cada paso (búsqueda en haz)

# Parámetros de cada tipo de componente (además de la línea base común)
PARAMETROS = {
    "singlete": ["is", "anchura", "profundidad"],
    "doblete": ["is", "qs", "anchura", "profundidad", "razon"],
    "sextete": ["is", "qs", "campo", "anchura", "profundidad", "razon23"],
}
# Intervalos físicos del Fe57: un ajuste fuera de ellos estaría imitando otra cosa (ruido, línea base)
LIMITES = {
    "is": (-0.5, 1.6), "qs": (-4.0, 4.0), "campo": (5.0, 60.0), "anchura": (0.15, 3.0),
    "profundidad": (0.0, 1.0), "razon23": (0.0, 4.0), "razon": (0.25, 4.0),
}
# Un sextete muy ancho imita una línea base curva o una absorción ancha sin estructura: se limita
LIMITES_TIPO = {"sextete": {"anchura": (0.15, 1.0), "qs": (-1.0, 1.0)}}
# Línea base: base · (1 + pendiente · v), por si el espectro no está bien plegado o normalizado
LIMITE_PENDIENTE = 0.02   # por mm/s


def limites(tipo, nombre):
    return LIMITES_TIPO.get(tipo, {}).get(nombre, LIMITES[nombre])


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


def leer_calibracion(ruta):
    """Recta de velocidad v = a·posición + b de cada mitad (LHS, RHS) de un .cal de Recoil.
    Las posiciones de Recoil son el índice del canal (desde 0) + 0.5: así lo dan sus picos
    de calibración comparados con un ajuste del espectro de α-Fe."""
    with open(ruta, encoding="latin-1") as f:
        lineas = [l.strip() for l in f]
    rectas = []
    for linea in lineas[2:4]:
        a, b = (float(x) for x in linea.split()[:2])
        rectas.append((a, b))
    if len(rectas) != 2:
        raise ValueError(f"{ruta}: no es un archivo de calibración de Recoil")
    return rectas


def plegar(cuentas, calibracion):
    """Velocidad de cada canal con la calibración y suma de las dos mitades (onda triangular):
    las cuentas de la segunda mitad se interpolan en las velocidades de la primera."""
    n = len(cuentas)
    mitad = n // 2
    posicion = np.arange(n) + 0.5
    (a1, b1), (a2, b2) = calibracion
    v1 = a1 * posicion[:mitad] + b1
    v2 = a2 * posicion[mitad:] + b2
    c1, c2 = cuentas[:mitad], cuentas[mitad:]
    orden = np.argsort(v2)
    v2, c2 = v2[orden], c2[orden]
    dentro = (v1 >= v2[0]) & (v1 <= v2[-1])
    v = v1[dentro]
    return v, c1[dentro] + np.interp(v, v2, c2)


def preparar(ruta, ruta_calibracion=None):
    """Velocidades, intensidades y su incertidumbre. Con una sola columna (cuentas por canal)
    hace falta la calibración."""
    datos = leer_espectro(ruta)
    if datos.shape[1] == 1:
        if ruta_calibracion is None:
            raise ValueError("El espectro está por canal: hace falta un archivo de calibración (.cal)")
        v, y = plegar(datos[:, 0], leer_calibracion(ruta_calibracion))
    else:
        v, y = datos[:, 0], datos[:, 1]
        orden = np.argsort(v)
        v, y = v[orden], y[orden]
    # Cuentas: error de Poisson. Transmisión ya normalizada: ruido estimado de las diferencias
    # entre puntos vecinos (la señal varía poco de un punto al siguiente)
    if np.all(y > 100) and np.allclose(y, np.round(y)):
        sigma = np.sqrt(y)
    else:
        sigma = np.full_like(y, 1.4826 * np.median(np.abs(np.diff(y) - np.median(np.diff(y)))) / np.sqrt(2))
    return v, y, sigma


# ---------------------------------------------------------------- 2. Descomponer

def lorentziana(v, centro, anchura):
    """Lorentziana de altura 1 y anchura total a media altura 'anchura'."""
    m = anchura / 2
    return m * m / ((v - centro) ** 2 + m * m)


def lineas(tipo, p):
    """Posiciones y profundidades relativas de las líneas de un componente."""
    if tipo == "singlete":
        return np.array([p["is"]]), np.array([1.0])
    if tipo == "doblete":
        # razon: profundidad de la línea de la derecha respecto a la de la izquierda (textura,
        # efecto Goldanskii-Karyagin); el área total no depende de ella
        return p["is"] + np.array([-0.5, 0.5]) * p["qs"], np.array([2.0, 2.0 * p["razon"]]) / (1 + p["razon"])
    pos = p["is"] + LINEAS_ALFA_FE * p["campo"] / CAMPO_ALFA_FE + SIGNO_CUADRUPOLO * p["qs"] / 2
    return pos, np.array([3.0, p["razon23"], 1.0, 1.0, p["razon23"], 3.0]) / 3.0


def absorcion(v, tipo, p):
    pos, rel = lineas(tipo, p)
    return p["profundidad"] * sum(r * lorentziana(v, x, p["anchura"]) for x, r in zip(pos, rel))


def area(tipo, p):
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


def ajustar(v, y, sigma, tipos, x0, fija=0.0):
    from scipy.optimize import least_squares

    inferior = [0.0, -LIMITE_PENDIENTE] + [limites(t, n)[0] for t in tipos for n in PARAMETROS[t]]
    superior = [np.inf, LIMITE_PENDIENTE] + [limites(t, n)[1] for t in tipos for n in PARAMETROS[t]]
    x0 = np.clip(x0, np.array(inferior) + 1e-9, np.array(superior) - 1e-9)
    r = least_squares(lambda x: (modelo(v, x, tipos, fija) - y) / sigma, x0,
                      bounds=(inferior, superior), x_scale="jac")
    return r.x, float(np.sum(r.fun ** 2))


def minimos(v, residuo, sigma):
    """Velocidad y profundidad (relativa) de los mínimos del residuo, de más a menos profundos."""
    from scipy.signal import find_peaks

    suave = np.convolve(residuo, np.ones(5) / 5, mode="same")
    picos, prop = find_peaks(-suave, prominence=4 * np.median(sigma) / np.sqrt(5))
    orden = np.argsort(-prop["prominences"])
    return [(v[i], -suave[i]) for i in picos[orden][:8]]


def candidatos(v, residuo_rel, sigma_rel):
    """Puntos de partida para un componente nuevo a partir de los mínimos del residuo."""
    mins = minimos(v, residuo_rel, sigma_rel)
    salida = []
    for x, h in mins[:3]:
        salida.append(("singlete", {"is": x, "anchura": 0.3, "profundidad": max(h, 1e-4)}))
    mins = mins[:6]
    for i, (x1, h1) in enumerate(mins):
        for x2, h2 in mins[i + 1:]:
            sep = abs(x2 - x1)
            h = max(min(h1, h2), 1e-4)
            if 0.2 <= sep <= 4.0:
                salida.append(("doblete", {"is": (x1 + x2) / 2, "qs": sep, "anchura": 0.3,
                                           "profundidad": h, "razon": h2 / h1 if x2 > x1 else h1 / h2}))
            # Los dos mínimos como las líneas 1 y 6, 2 y 5 o 3 y 4 de un sextete: las exteriores
            # pueden quedar fuera del intervalo de velocidades medido
            for k in (5, 4, 3):
                campo = sep * CAMPO_ALFA_FE / (2 * LINEAS_ALFA_FE[k])
                if LIMITES["campo"][0] <= campo <= LIMITES["campo"][1]:
                    salida.append(("sextete", {"is": (x1 + x2) / 2, "qs": 0.0, "campo": campo, "anchura": 0.3,
                                               "profundidad": h, "razon23": 2.0}))
    # Un doblete poco resuelto y una absorción ancha centrada en el mínimo más profundo
    if mins:
        x, h = mins[0]
        salida.append(("doblete", {"is": x, "qs": 0.5, "anchura": 0.3, "profundidad": max(h / 2, 1e-4), "razon": 1.0}))
        salida.append(("singlete", {"is": x, "anchura": 1.5, "profundidad": max(h / 3, 1e-4)}))
    return salida


def en_limite(tipo, p):
    """Un componente con el IS, el QS o la anchura en el límite del intervalo físico no es real:
    está imitando otra cosa (la línea base, ruido en el borde del espectro)."""
    for nombre in ("is", "qs", "anchura"):
        if nombre not in p:
            continue
        a, b = limites(tipo, nombre)
        margen = 1e-3 * (b - a)
        if p[nombre] < a + margen or p[nombre] > b - margen:
            return True
    return False


def ampliar(v, y, sigma, tipos, x):
    """Modelos con un componente más que (tipos, x): los FINALISTAS mejores, como (tipos, x, χ²)."""
    residuo_rel = (y - modelo(v, x, tipos)) / x[0]
    # Ajuste rápido: solo el componente nuevo (y la línea base), con los demás fijos
    _, comps = desempaquetar(x, tipos)
    fija = sum((absorcion(v, t, c) for t, c in zip(tipos, comps)), np.zeros_like(v))
    rapidos = []
    for tipo, p in candidatos(v, residuo_rel, sigma / x[0]):
        x0 = np.concatenate([x[:2], [p[nombre] for nombre in PARAMETROS[tipo]]])
        xa, chi2a = ajustar(v, y, sigma, [tipo], x0, fija)
        rapidos.append((chi2a, tipo, xa))
    rapidos.sort(key=lambda r: r[0])
    # Ajuste completo, todos los componentes a la vez, de los mejores
    hijos = []
    for _, tipo, xa in rapidos[:FINALISTAS]:
        nuevos = tipos + [tipo]
        xc, chi2c = ajustar(v, y, sigma, nuevos, np.concatenate([xa[:2], x[2:], xa[2:]]))
        if not en_limite(tipo, desempaquetar(xc, nuevos)[1][-1]):
            hijos.append((nuevos, xc, chi2c))
    return hijos


def descomponer(v, y, sigma):
    """
    Búsqueda en haz: en cada paso se añade un componente a los HAZ mejores modelos del paso
    anterior y se conservan los HAZ mejores resultados. Añadir componentes de uno en uno y
    quedarse solo con el mejor falla cuando el primer componente mezcla líneas de dos fases
    (un sextete que usa las de un doblete); con varios caminos abiertos se recupera.
    Se para cuando el BIC deja de mejorar o lo que queda es ruido. Devuelve tipos, parámetros y χ².
    """
    n = len(v)
    base0 = np.percentile(y, 90)
    x = np.array([base0, 0.0])
    chi2 = float(np.sum(((y - base0) / sigma) ** 2))

    def bic(modelo_):
        return modelo_[2] + len(modelo_[1]) * np.log(n)

    def es_ruido(modelo_):
        # χ² reducido dentro de 3 desviaciones de 1: no hay más componentes que buscar
        libres = n - len(modelo_[1])
        return modelo_[2] / libres < 1 + 3 * np.sqrt(2 / libres)

    mejor = ([], x, chi2)
    haz = [mejor]
    for _ in range(MAX_COMPONENTES):
        if es_ruido(mejor):
            break
        hijos = [h for m in haz for h in ampliar(v, y, sigma, m[0], m[1])]
        if not hijos:
            break
        hijos.sort(key=bic)
        if bic(mejor) - bic(hijos[0]) < MEJORA_BIC:
            break
        mejor = hijos[0]
        haz = hijos[:HAZ]
    return mejor


# ---------------------------------------------------------------- 3. Verificar

def leer_huellas(rutas):
    """Huellas de los materiales: 'nombre = material_nexus ; isotopo ; sitio | sitio ...',
    con cada sitio 'singlete IS', 'doblete IS QS' o 'sextete IS 2ε B'."""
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
                valores = [float(p) for p in partes[1:]]
                tipo = partes[0]
                p = {"is": valores[0]}
                if tipo == "doblete":
                    p["qs"] = valores[1]
                elif tipo == "sextete":
                    p["qs"], p["campo"] = valores[1], valores[2]
                sitios.append((tipo, p))
            materiales.append({"nombre": nombre, "nexus": campos[0], "isotopo": campos[1], "sitios": sitios})
    return materiales


def distancia(tipo, p, tipo_sitio, sitio):
    """Distancia normalizada por las tolerancias, o None si no son compatibles. Un singlete y un
    doblete poco desdoblado se confunden: se comparan como dobletes (el singlete con QS = 0)."""
    def como_doblete(t, q):
        return abs(q.get("qs", 0.0)) if t in ("singlete", "doblete") else None

    if (tipo == "sextete") != (tipo_sitio == "sextete"):
        return None
    d = [(p["is"] - sitio["is"]) / TOL_IS]
    if tipo == "sextete":
        d += [(p["qs"] - sitio["qs"]) / TOL_QS, (p["campo"] - sitio["campo"]) / TOL_CAMPO]
    else:
        d.append((como_doblete(tipo, p) - como_doblete(tipo_sitio, sitio)) / TOL_QS)
    return None if max(abs(x) for x in d) > 1 else float(np.sqrt(np.mean(np.square(d))))


def verificar(tipos, comps, materiales, isotopo="Fe57"):
    """Material y sitio de cada componente (o None) y el veredicto: 'si' si todo componente con
    área apreciable se explica por materiales de los que aparecen todos sus sitios, 'parcial' si
    solo algunos, 'no' si ninguno."""
    materiales = [m for m in materiales if m["isotopo"] == isotopo]
    areas = np.array([area(t, c) for t, c in zip(tipos, comps)])
    fracciones = areas / areas.sum() if areas.sum() > 0 else areas

    # Para cada material, la mejor asignación de sus sitios a componentes distintos (voraz)
    asignacion = {}   # índice de componente → (material, sitio, distancia)
    completos = []
    for m in materiales:
        usados, total = {}, 0.0
        for k, (tipo_sitio, sitio) in enumerate(m["sitios"]):
            opciones = [(distancia(t, c, tipo_sitio, sitio), i) for i, (t, c) in enumerate(zip(tipos, comps))
                        if i not in usados]
            opciones = [(d, i) for d, i in opciones if d is not None]
            if not opciones:
                break
            d, i = min(opciones)
            usados[i] = (k, d)
            total += d
        else:
            completos.append((total / len(m["sitios"]), m, usados))
    # Los materiales que mejor encajan eligen primero
    for _, m, usados in sorted(completos, key=lambda c: c[0]):
        if any(i in asignacion for i in usados):
            continue
        for i, (k, d) in usados.items():
            asignacion[i] = (m["nombre"], k + 1, d, m["nexus"])

    importantes = [i for i in range(len(tipos)) if fracciones[i] >= AREA_MINIMA]
    explicados = [i for i in importantes if i in asignacion]
    if importantes and len(explicados) == len(importantes):
        veredicto = "si"
    elif explicados:
        veredicto = "parcial"
    else:
        veredicto = "no"
    return veredicto, fracciones, asignacion


# ---------------------------------------------------------------- Comando

def comando_verificar(args):
    import time

    inicio = time.perf_counter()
    v, y, sigma = preparar(args.archivo, args.calibracion)
    tipos, x, chi2 = descomponer(v, y, sigma)
    base, comps = desempaquetar(x, tipos)
    materiales = leer_huellas(args.huellas)
    veredicto, fracciones, asignacion = verificar(tipos, comps, materiales, args.isotopo)

    # Tabla: velocidad, datos y ajuste normalizados por la línea base, y la transmisión de cada componente
    # Normalizar por la línea base (con su pendiente): fuera de las líneas, transmisión 1
    fondo = base[0] * (1 + base[1] * v)
    columnas = [v, y / fondo, modelo(v, x, tipos) / fondo]
    columnas += [1 - absorcion(v, t, c) for t, c in zip(tipos, comps)]
    nombres = ["velocidad", "datos", "ajuste"] + [f"componente{i + 1}" for i in range(len(tipos))]
    np.savetxt(args.salida_datos, np.column_stack(columnas), fmt="%.8g", header=" ".join(nombres), comments="")

    libres = len(v) - len(x)
    rango = (float(v.min()), float(v.max()))
    with open(args.salida_informe, "w", encoding="utf-8") as f:
        f.write(f"veredicto={veredicto}\n")
        f.write(f"chi2_reducido={chi2 / max(libres, 1):.4g}\n")
        f.write(f"puntos={len(v)}\n")
        f.write(f"velocidad_min={rango[0]:.4f}\nvelocidad_max={rango[1]:.4f}\n")
        f.write(f"materiales={len([m for m in materiales if m['isotopo'] == args.isotopo])}\n")
        # componente=tipo;IS;QS;B;anchura;fracción;material;sitio;material_nexus (vacíos si no aplica)
        for i, (t, c) in enumerate(zip(tipos, comps)):
            qs = f"{c['qs']:.4f}" if "qs" in c else ""
            if t == "doblete":
                qs = f"{abs(c['qs']):.4f}"
            campo = f"{c['campo']:.3f}" if "campo" in c else ""
            m = asignacion.get(i)
            material = f"{m[0]};{m[1]};{m[3]}" if m else ";;"
            f.write(f"componente={t};{c['is']:.4f};{qs};{campo};{c['anchura']:.4f};{fracciones[i]:.4f};{material}\n")
    print(f"Verificación: {veredicto}, {len(tipos)} componente(s), "
          f"{time.perf_counter() - inicio:.2f} s")

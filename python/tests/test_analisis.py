# Pruebas del análisis de espectros experimentales (analisis.py).
#
#   python -m pytest python/tests
#
# Las que simulan espectros con Nexus se saltan si Nexus no está instalado. Las de espectros
# reales solo se ejecutan si la variable MOSS_ESPECTROS apunta a la carpeta con
# Fe221205.txt (α-Fe por canal) y beta-hematina-acuoso-rt.txt.
import os
import sys

import numpy as np
import pytest

CARPETA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
sys.path.insert(0, CARPETA)
import analisis as a  # noqa: E402

HUELLAS = [os.path.join(CARPETA, "HuellasMateriales.txt")]
N = 512


def analizar(archivo, opc=None, calibracion=None):
    """Preparar, descomponer, incertidumbres y verificar: el mejor modelo."""
    opc = opc or a.Opciones()
    vel, y, s, _ = a.preparar(archivo, calibracion)
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    a.verificar(mejor, a.leer_huellas(HUELLAS, CARPETA), opc, a.ISO.nombre)
    return mejor


def materiales(m):
    """Materiales de la mejor hipótesis."""
    return set(m.hipotesis[0]["materiales"]) if m.hipotesis else set()


def guardar(ruta, *columnas):
    np.savetxt(ruta, np.column_stack(columnas), fmt="%.6f")
    return str(ruta)


def velocidad_transductor(vmax=6.0, no_lineal=0.12, pico=255.5):
    """Velocidad de cada canal de una onda triangular con una no linealidad (la velocidad se
    queda corta en el centro de cada rama), como la de un transductor real."""
    v, subida = a.velocidades_triangulo(N, vmax, pico)
    return v + no_lineal * ((v / vmax) ** 2 - 1), subida


def cuentas(v, componentes, total=2e6, semilla=0):
    """Espectro por canal con el modelo de absorbente delgado y ruido de Poisson."""
    rng = np.random.default_rng(semilla)
    absorcion = sum(a.absorcion(v, t, p) for t, p in componentes)
    return rng.poisson(total * (1 - absorcion)).astype(float)


ALFA_FE = ("sextete", {"is": 0.0, "qs": 0.0, "campo": 33.0, "anchura": 0.25, "profundidad": 0.08, "razon23": 2.0})
HEMATITA = ("sextete", {"is": 0.37, "qs": -0.20, "campo": 51.7, "anchura": 0.28, "profundidad": 0.05, "razon23": 2.0})


# ---------------------------------------------------------------- Calibración y plegado

def test_calibracion_alfa_fe_recupera_la_velocidad():
    v, _ = velocidad_transductor()
    calculada, info = a.calibrar_alfa_fe(cuentas(v, [ALFA_FE]))
    # Lejos de los extremos de cada rama (donde la onda da la vuelta) la velocidad debe coincidir
    lejos = np.abs(v) < 5.5
    assert np.max(np.abs(calculada - v)[lejos]) < 0.01
    assert all(info["cuadratica"])


def test_muestra_calibrada_con_alfa_fe(tmp_path):
    v, _ = velocidad_transductor(vmax=10.0)
    ref = guardar(tmp_path / "alfa.txt", cuentas(v, [ALFA_FE], semilla=1))
    muestra = guardar(tmp_path / "muestra.txt", cuentas(v, [HEMATITA], semilla=2))
    vel, y, s, info = a.preparar(muestra, ("alfa_fe", ref))
    mejor, _ = a.descomponer(vel, y, s)
    _, comps = a.desempaquetar(mejor.x, mejor.tipos)
    assert mejor.tipos == ["sextete"]
    assert comps[0]["is"] == pytest.approx(0.37, abs=0.01)
    assert comps[0]["campo"] == pytest.approx(51.7, abs=0.15)


def test_plegado_por_simetria_encuentra_el_pico():
    v, _ = a.velocidades_triangulo(N, 10.0, 257.3)
    _, _, pico, diferencia = a.plegar_por_simetria(cuentas(v, [HEMATITA]), 10.0)
    assert pico == pytest.approx(257.3, abs=0.2)
    assert diferencia < 1.5


# ---------------------------------------------------------------- Ajuste e incertidumbres

def test_incertidumbre_cubre_el_valor_real(tmp_path):
    doblete = ("doblete", {"is": 1.05, "qs": 2.6, "anchura": 0.3, "profundidad": 0.04, "razon": 1.0})
    v = np.linspace(-4, 4, N)
    vel, y, s, _ = a.preparar(guardar(tmp_path / "d.txt", v, cuentas(v, [doblete], total=1e6)))
    opc = a.Opciones()
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    _, comps = a.desempaquetar(mejor.x, mejor.tipos)
    _, sig = a.desempaquetar(mejor.sigma, mejor.tipos)
    assert mejor.tipos == ["doblete"]
    for nombre, real in (("is", 1.05), ("qs", 2.6)):
        assert 0 < sig[0][nombre] < 0.05
        assert abs(comps[0][nombre] - real) < 3 * sig[0][nombre]


def test_referencia_libre_recupera_el_desplazamiento(tmp_path):
    # Fuente de Co en Rh: el espectro sale desplazado −0.114 mm/s respecto al α-Fe
    desplazada = ("sextete", dict(HEMATITA[1], **{"is": 0.37 - 0.114}))
    v = np.linspace(-10, 10, N)
    mejor = analizar(guardar(tmp_path / "h.txt", v, cuentas(v, [desplazada])), a.Opciones(referencia_is=None))
    assert mejor.veredicto == "si"
    assert materiales(mejor) == {"hematita"}
    assert mejor.hipotesis[0]["referencia"] == pytest.approx(0.114, abs=0.03)


def test_escala_libre_recupera_el_factor(tmp_path):
    # La velocidad del archivo es un 7 % menor que la real: k = 1.07
    componentes = [ALFA_FE, HEMATITA]
    v = np.linspace(-10, 10, N)
    archivo = guardar(tmp_path / "e.txt", v / 1.07, cuentas(v, componentes))
    mejor = analizar(archivo, a.Opciones(escala=(0.75, 1.25)))
    assert mejor.veredicto == "si"
    assert materiales(mejor) == {"alfa-Fe", "hematita"}
    assert mejor.hipotesis[0]["escala"] == pytest.approx(1.07, abs=0.005)
    assert mejor.confianza == "media"


def test_escala_y_referencia_libres_con_un_doblete_es_indeterminado(tmp_path):
    # Un doblete solo da IS y QS: con k y δ libres no queda nada para confirmar
    doblete = ("doblete", {"is": 0.0, "qs": 0.3, "anchura": 0.25, "profundidad": 0.05, "razon": 1.0})
    v = np.linspace(-4, 4, N)
    mejor = analizar(guardar(tmp_path / "d.txt", v, cuentas(v, [doblete])),
                     a.Opciones(escala=(0.5, 2.0), referencia_is=None))
    assert mejor.veredicto in ("indeterminado", "no")
    assert mejor.confianza in ("indeterminada", "")


def test_formula_descarta_materiales(tmp_path):
    v = np.linspace(-10, 10, N)
    archivo = guardar(tmp_path / "h.txt", v, cuentas(v, [HEMATITA]))
    con_oxigeno = analizar(archivo, a.Opciones(elementos=a.elementos_de("Fe2O3")))
    assert materiales(con_oxigeno) == {"hematita"}
    assert con_oxigeno.descartados == 3      # permalloy y acero tienen Ni o Cr; la goethita, H
    sin_oxigeno = analizar(archivo, a.Opciones(elementos=a.elementos_de("Fe, Cr, Ni")))
    assert sin_oxigeno.veredicto == "no"     # la hematita y la magnetita quedan descartadas


def test_elementos_de_formula():
    assert a.elementos_de("C34H32FeN4O4") == {"C", "H", "Fe", "N", "O"}
    assert a.elementos_de("Fe, O, C") == {"Fe", "O", "C"}


def test_pendiente_fija(tmp_path):
    v = np.linspace(-10, 10, N)
    vel, y, s, _ = a.preparar(guardar(tmp_path / "h.txt", v, cuentas(v, [HEMATITA])))
    mejor, _ = a.descomponer(vel, y, s, a.Opciones(pendiente=0.0))
    assert mejor.x[1] == 0.0


# ---------------------------------------------------------------- Biblioteca y temperatura

def huella(nombre):
    return next(m for m in a.leer_huellas(HUELLAS, CARPETA) if m["nombre"] == nombre)


def componentes_de(nombre, temperatura, anchura=0.28, profundidad=0.05):
    """Los sitios de una huella a esa temperatura como componentes para simular, con el área de
    cada sitio proporcional a su peso."""
    sitios = a.sitios_a_temperatura(huella(nombre), temperatura)
    pesos = [s["peso"] or 1.0 for s in sitios]
    return [(s["tipo"], dict(s["p"], anchura=anchura, profundidad=profundidad * w / max(pesos), razon23=2.0, razon=1.0))
            for s, w in zip(sitios, pesos)]


def test_valor_con_incertidumbre():
    assert a.valor_incertidumbre("0.37(2)") == (0.37, pytest.approx(0.02))
    assert a.valor_incertidumbre("51.7(5)") == (51.7, pytest.approx(0.5))
    assert a.valor_incertidumbre("29.0(15)") == (29.0, pytest.approx(1.5))
    assert a.valor_incertidumbre("-0.09") == (-0.09, None)


def test_huellas_a_otra_temperatura():
    magnetita = huella("magnetita")
    assert [s["peso"] for s in magnetita["sitios"]] == [1.0, 2.0]
    a600 = a.sitios_a_temperatura(magnetita, 600.0)
    # El campo baja al acercarse a la temperatura de Curie y el IS baja por el Doppler de segundo orden
    assert a600[0]["p"]["campo"] < 49.0 - 3
    assert a600[0]["p"]["is"] < 0.27 - 0.1
    assert a.sitios_a_temperatura(magnetita, 900.0) is None       # por encima de la temperatura de Curie
    assert a.sitios_a_temperatura(huella("hematita"), 80.0) is None   # por debajo de la de Morin


def test_kuzmin_alfa_fe_a_baja_temperatura():
    # Mössbauer Mineral Handbook: α-Fe 33.9 T e IS +0.11 a 4.2 K; el campo medio daba 33.27 T
    sitio = a.sitios_a_temperatura(huella("alfa-Fe"), 4.2)[0]["p"]
    assert sitio["campo"] == pytest.approx(33.9, abs=0.3)
    assert sitio["is"] == pytest.approx(0.11, abs=0.02)


def test_goethita_de_4K_a_temperatura_ambiente():
    # Manual: mediana a temperatura ambiente 36 T (con mucha dispersión) e IS 0.38
    sitio = a.sitios_a_temperatura(huella("goethita"), 295.0)[0]["p"]
    assert 33 < sitio["campo"] < 38
    assert sitio["is"] == pytest.approx(0.38, abs=0.04)
    assert a.sitios_a_temperatura(huella("goethita"), 420.0) is None   # por encima de T_Néel


def test_refinamiento_de_un_material_que_no_esta_en_nexus(tmp_path):
    # La maghemita no está en la biblioteca de Nexus: se construye con la fórmula y la densidad
    nx = pytest.importorskip("nexus")
    import refinar
    m = refinar.material_nexus(huella("maghemita"), 295.0)
    assert m[1] is True                                   # composición real, no la genérica
    assert m[0].density.value == pytest.approx(4.87)


def test_temperatura_conocida_y_libre(tmp_path):
    v = np.linspace(-10, 10, N)
    archivo = guardar(tmp_path / "m.txt", v, cuentas(v, componentes_de("magnetita", 600.0)))
    assert materiales(analizar(archivo, a.Opciones(temperatura=600.0))) == {"magnetita"}
    assert "magnetita" not in materiales(analizar(archivo, a.Opciones(temperatura=295.0)))
    libre = analizar(archivo, a.Opciones(temperatura=None))
    assert materiales(libre) == {"magnetita"}
    assert libre.hipotesis[0]["temperatura"] == pytest.approx(600.0, rel=0.1)


def test_hematita_por_debajo_de_morin(tmp_path):
    v = np.linspace(-10, 10, N)
    archivo = guardar(tmp_path / "h.txt", v, cuentas(v, componentes_de("hematita (bajo Morin)", 80.0)))
    assert materiales(analizar(archivo, a.Opciones(temperatura=80.0))) == {"hematita (bajo Morin)"}


def test_razon_de_areas_descarta_magnetita_imposible(tmp_path):
    # Los dos sextetes de la magnetita, pero con el sitio A tres veces más intenso que el B
    sitios = componentes_de("magnetita", 295.0)
    sitios[0][1]["profundidad"], sitios[1][1]["profundidad"] = 0.06, 0.02
    v = np.linspace(-10, 10, N)
    archivo = guardar(tmp_path / "m.txt", v, cuentas(v, sitios))
    assert "magnetita" not in materiales(analizar(archivo))


# ---------------------------------------------------------------- Espectros simulados con Nexus

def espectro_nexus(capas, vmax, fwhm_campo=0.0, isotopo="Fe57"):
    """Espectro calculado con Nexus; fwhm_campo > 0: distribución gaussiana del campo (T)."""
    nx = pytest.importorskip("nexus")
    v = np.linspace(-vmax, vmax, N)
    muestra = []
    for material, sitios, espesor in capas:
        m = nx.Material.Template(getattr(nx.lib.material, material))
        m.hyperfine_sites = [nx.Hyperfine(magnetic_field=b, isotropic=True, isomer=is_, quadrupole=q, weight=w)
                             for is_, b, q, w in sitios]
        if fwhm_campo > 0:
            for h in m.hyperfine_sites:
                h.SetMagneticFieldDistribution(nx.lib.distribution.Gaussian(41, fwhm_campo))
        muestra.append(nx.Layer(material=m, thickness=espesor))
    exp = nx.Experiment(beam=nx.Beam(polarization=0), objects=[nx.Sample(layers=muestra)],
                        isotope=getattr(nx.lib.moessbauer, isotopo))
    t = np.real(np.array(nx.MoessbauerSpectrum(experiment=exp, velocity=v, id="s").Calculate())).flatten()
    return v, np.random.default_rng(1).poisson(1e6 * t / t.max()).astype(float)


FE = ("Fe", [(0.0, 33.0, 0, 1)], 1500)
HEMATITA_NX = ("Fe2O3", [(0.37, 51.7, -0.20, 1)], 3000)
DESCONOCIDO = ("Fe2O3", [(1.05, 0, 2.6, 1)], 2000)


@pytest.mark.parametrize("capas, vmax, veredicto, esperados", [
    ([HEMATITA_NX], 10, "si", {"hematita"}),
    ([("Fe3O4", [(0.27, 49.0, 0.0, 1), (0.67, 46.0, 0.0, 2)], 3000)], 10, "si", {"magnetita"}),
    ([FE, HEMATITA_NX], 10, "si", {"alfa-Fe", "hematita"}),
    ([("SS_enriched", [(-0.09, 0, 0, 1)], 50)], 4, "si", {"acero inoxidable"}),
    ([DESCONOCIDO], 4, "no", set()),
    ([FE, DESCONOCIDO], 8, "parcial", {"alfa-Fe"}),
], ids=["hematita", "magnetita", "alfaFe+hematita", "acero", "desconocido", "alfaFe+desconocido"])
def test_identifica_materiales_simulados_con_nexus(tmp_path, capas, vmax, veredicto, esperados):
    v, y = espectro_nexus(capas, vmax)
    mejor = analizar(guardar(tmp_path / "e.txt", v, y))
    assert mejor.veredicto == veredicto
    assert globals()["materiales"](mejor) == esperados
    if veredicto != "no":
        assert mejor.confianza == "alta"


def test_distribucion_de_campo_simulada_con_nexus(tmp_path):
    # Hematita con una distribución gaussiana del campo de σ = 2 T (FWHM 4.71 T)
    v, y = espectro_nexus([HEMATITA_NX], 10, fwhm_campo=4.71)
    vel, y, s, _ = a.preparar(guardar(tmp_path / "d.txt", v, y))
    opc = a.Opciones()
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    a.verificar(mejor, a.leer_huellas(HUELLAS, CARPETA), opc)
    _, comps = a.desempaquetar(mejor.x, mejor.tipos)
    assert mejor.tipos == ["sextete_dist"]
    assert comps[0]["sigma_campo"] == pytest.approx(2.0, abs=0.15)
    assert comps[0]["campo"] == pytest.approx(51.7, abs=0.2)
    assert materiales(mejor) == {"hematita"}


# ---------------------------------------------------------------- Refinamiento con Nexus

def test_composicion_de_formula():
    import refinar
    assert refinar.composicion("C34H32FeN4O4") == [["C", 34.0], ["H", 32.0], ["Fe", 1.0], ["N", 4.0], ["O", 4.0]]
    assert refinar.composicion("Ni80Fe20") == [["Ni", 80.0], ["Fe", 20.0]]


def test_textura_a_orientacion_de_nexus():
    import refinar
    assert refinar.orientacion("doblete", {"razon": 1.0})[0] == {"isotropic": True}
    angulos, signo = refinar.orientacion("doblete", {"razon": 0.7})
    assert not angulos["isotropic"] and signo == -1.0          # la línea intensa a la izquierda
    angulos, _ = refinar.orientacion("sextete", {"razon23": 3.5})
    assert angulos["magnetic_theta"] == angulos["quadrupole_beta"]


def test_refinamiento_recupera_la_fraccion_de_cada_fase(tmp_path):
    nx = pytest.importorskip("nexus")
    import refinar
    v, y = espectro_nexus([FE, HEMATITA_NX], 10)
    vel, y, s, _ = a.preparar(guardar(tmp_path / "e.txt", v, y))
    opc = a.Opciones()
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    usados = a.verificar(mejor, a.leer_huellas(HUELLAS, CARPETA), opc)
    r = refinar.refinar(vel, y, s, mejor, mejor.hipotesis[0], usados, opc)
    # Fracción real de hierro en el α-Fe: 1500 nm de Fe frente a 3000 nm de Fe2O3
    fe, he = nx.lib.material.Fe, nx.lib.material.Fe2O3
    n_fe = fe.isotope_number_density / fe.abundance.value * 1500
    n_he = he.isotope_number_density / he.abundance.value * 3000
    nombres = [f["nombre"] for f in r["fases"]]
    assert r["fracciones"][nombres.index("alfa-Fe")] == pytest.approx(n_fe / (n_fe + n_he), abs=0.01)
    assert r["chi2_reducido"] < 1.2


def test_editor_recalcula_ajusta_y_restaura(tmp_path):
    """El proceso del editor (moss_engine editor): cargar el candidato refinado, recalcular con
    un IS cambiado (empeora el ajuste), ajustar ese IS (lo recupera) y restaurar."""
    pytest.importorskip("nexus")
    import subprocess
    v, y = espectro_nexus([FE, HEMATITA_NX], 10)
    archivo = guardar(tmp_path / "e.txt", v, y)
    p = subprocess.Popen([sys.executable, "-u", os.path.join(CARPETA, "moss_engine.py"), "editor", "--archivo", archivo,
                          "--huellas", *HUELLAS], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                         stderr=subprocess.DEVNULL, text=True, encoding="utf-8", cwd=tmp_path)

    def pedir(peticion=None):
        if peticion:
            p.stdin.write(peticion + "\n")
            p.stdin.flush()
        lineas = []
        while (linea := p.stdout.readline().rstrip("\n")) != "fin":
            lineas.append(linea)
        assert not any(l.startswith("error=") for l in lineas), lineas
        return {l.split("=", 1)[0]: l.split("=", 1)[1] for l in lineas if "=" in l}, lineas

    try:
        assert pedir()[1] == ["listo"]
        r, lineas = pedir("cargar 1 1")
        comps = [l.split("=", 1)[1].split(";") for l in lineas if l.startswith("componente=")]
        chi2 = float(r["chi2"])
        assert chi2 < 1.2
        is0 = float(comps[0][3])
        otro = f"is={is0 + 0.1}"
        tokens = [otro] + ["is=" + c[3] for c in comps[1:]]
        assert float(pedir("calcular " + " ".join(tokens))[0]["chi2"]) > 10 * chi2
        r, lineas = pedir("ajustar 0:is " + " ".join(tokens))
        ajustado = [l.split("=", 1)[1].split(";") for l in lineas if l.startswith("componente=")][0]
        assert float(ajustado[3]) == pytest.approx(is0, abs=0.01)
        assert float(r["chi2"]) == pytest.approx(chi2, rel=0.05)
        # Una componente añadida (un doblete que no está en los datos) empeora el ajuste, en su fase propia
        tokens = ["is=" + c[3] for c in comps]
        r, lineas = pedir("anadir doblete 0.4 0.8 0 " + " ".join(tokens))
        nuevas = [l.split("=", 1)[1].split(";") for l in lineas if l.startswith("componente=")]
        assert len(nuevas) == len(comps) + 1 and nuevas[-1][0] == "doblete"
        assert int(nuevas[-1][1]) == sum(l.startswith("fase=") for l in lineas) - 1
        assert sum(l.startswith("curva=") for l in lineas) == len(comps) + 1
        assert float(r["chi2"]) > 2 * chi2
        r, lineas = pedir("quitar " + str(len(comps)) + " " + " ".join(tokens + ["is=0.4"]))
        assert sum(l.startswith("componente=") for l in lineas) == len(comps)
        assert float(r["chi2"]) == pytest.approx(chi2, rel=0.05)
        p.stdin.write("quitar 0 " + " ".join(tokens) + "\n")
        p.stdin.flush()
        lineas = []
        while (linea := p.stdout.readline().rstrip("\n")) != "fin":
            lineas.append(linea)
        assert lineas[0].startswith("error=")   # las del refinamiento no se quitan
        pedir("anadir sextete_dist 0.3 0 33 " + " ".join(tokens))
        r, lineas = pedir("restaurar")
        assert sum(l.startswith("componente=") for l in lineas) == len(comps)
        assert float(r["chi2"]) == pytest.approx(chi2, rel=1e-6)
        # Mod Simple: el ensanchamiento de la 2 ligado al de la 1 (campo 10 de cada componente: ens)
        r, lineas = pedir("restringir 1:ens=0*1+0 " + " ".join(tokens))
        ligadas = [l.split("=", 1)[1].split(";") for l in lineas if l.startswith("componente=")]
        assert ligadas[1][10] == ligadas[0][10]
        assert "regla=1;ens;0;1;0" in lineas
        r, lineas = pedir("restringir - " + " ".join(tokens))
        assert not any(l.startswith("regla=") for l in lineas)
    finally:
        p.stdin.write("salir\n")
        p.stdin.flush()
        assert p.wait(timeout=30) == 0


def test_comparacion_con_nexus_ordena_los_candidatos(tmp_path):
    pytest.importorskip("nexus")
    import refinar
    v, y = espectro_nexus([FE, HEMATITA_NX], 10)
    vel, y, s, _ = a.preparar(guardar(tmp_path / "e.txt", v, y))
    opc = a.Opciones()
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    usados = a.verificar(mejor, a.leer_huellas(HUELLAS, CARPETA), opc)
    resultados, pesos, maximo, _ = refinar.comparar(vel, y, s, mejor, usados, opc, 3)
    assert set(resultados[0][1]["materiales"]) == {"alfa-Fe", "hematita"}
    assert pesos[0] > 0.9 and maximo == 2
    # Un candidato que explica menos componentes no compite aunque ajuste igual (capa sin identificar)
    assert all(p == 0 for (_, hip, _), p in zip(resultados, pesos) if hip["explicados"] < maximo)


# ---------------------------------------------------------------- Otros isótopos (¹¹⁹Sn)

@pytest.fixture
def estano():
    """Analiza como ¹¹⁹Sn durante la prueba y vuelve al ⁵⁷Fe al terminar."""
    a.usar_isotopo(a.cargar_isotopo("Sn119", CARPETA))
    yield
    a.usar_isotopo(a.isotopo_fe57())


def test_patron_desde_factores_g_reproduce_el_alfa_fe():
    g = a.isotopo_desde_datos("Fe57", 0.18121, -0.10348, 14412.497, 0.0970, 56.935)
    assert np.allclose(g.coef, a.isotopo_fe57().coef, rtol=0.002)
    assert list(g.clase) == [0, 1, 2, 2, 1, 0] and list(g.signo_q) == [1, -1, -1, -1, -1, 1]


def test_isotopo_no_soportado():
    with pytest.raises(ValueError, match="1/2 → 3/2"):
        a.cargar_isotopo("Eu151", CARPETA)


def test_sextete_de_estano_simulado_con_nexus(tmp_path, estano):
    v, y = espectro_nexus([("SnO2", [(1.5, 10.0, 0.3, 1)], 2000)], 12, isotopo="Sn119")
    vel, y, s, _ = a.preparar(guardar(tmp_path / "s.txt", v, y))
    mejor, _ = a.descomponer(vel, y, s, a.Opciones())
    _, comps = a.desempaquetar(mejor.x, mejor.tipos)
    assert mejor.tipos == ["sextete"]
    assert comps[0]["campo"] == pytest.approx(10.0, abs=0.05)
    assert comps[0]["qs"] == pytest.approx(0.3, abs=0.02)


@pytest.mark.parametrize("capas, esperados", [
    ([("SnO2", [(0.0, 0, 0.5, 1)], 2000)], {"SnO2"}),
    ([("SnO", [(2.7, 0, 1.4, 1)], 2000)], {"SnO"}),
    ([("SnO2", [(0.0, 0, 0.5, 1)], 1500), ("SnO", [(2.7, 0, 1.4, 1)], 1500)], {"SnO2", "SnO"}),
], ids=["SnO2", "SnO", "SnO2+SnO"])
def test_identifica_oxidos_de_estano(tmp_path, estano, capas, esperados):
    v, y = espectro_nexus(capas, 8, isotopo="Sn119")
    mejor = analizar(guardar(tmp_path / "e.txt", v, y))
    assert mejor.veredicto == "si" and mejor.confianza == "alta"
    assert materiales(mejor) == esperados


def test_refinamiento_de_estano(tmp_path, estano):
    nx = pytest.importorskip("nexus")
    import refinar
    v, y = espectro_nexus([("SnO2", [(0.0, 0, 0.5, 1)], 1500), ("SnO", [(2.7, 0, 1.4, 1)], 1500)], 8, isotopo="Sn119")
    vel, y, s, _ = a.preparar(guardar(tmp_path / "e.txt", v, y))
    opc = a.Opciones()
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    usados = a.verificar(mejor, a.leer_huellas(HUELLAS, CARPETA), opc, "Sn119")
    r = refinar.refinar(vel, y, s, mejor, mejor.hipotesis[0], usados, opc)
    s2, s1 = nx.lib.material.SnO2, nx.lib.material.SnO
    n2 = s2.isotope_number_density / s2.abundance.value * 1500
    n1 = s1.isotope_number_density / s1.abundance.value * 1500
    nombres = [f["nombre"] for f in r["fases"]]
    assert r["fracciones"][nombres.index("SnO2")] == pytest.approx(n2 / (n1 + n2), abs=0.02)


# ---------------------------------------------------------------- Espectros reales (opcional)

ESPECTROS = os.environ.get("MOSS_ESPECTROS")
reales = pytest.mark.skipif(not ESPECTROS, reason="MOSS_ESPECTROS no está definida")


@reales
def test_real_alfa_fe_calibrado_consigo_mismo():
    ref = os.path.join(ESPECTROS, "Fe221205.txt")
    mejor = analizar(ref, calibracion=("alfa_fe", ref))
    assert mejor.veredicto == "si"
    assert materiales(mejor) == {"alfa-Fe"}


@reales
def test_real_alfa_fe_sin_calibracion_ajusta_escala_y_referencia():
    # Solo la velocidad máxima aproximada (±10 %) y la referencia libre: debe seguir siendo α-Fe
    ref = os.path.join(ESPECTROS, "Fe221205.txt")
    mejor = analizar(ref, a.Opciones(escala=(0.9, 1.1), referencia_is=None), ("vmax", 4.7, None))
    assert "alfa-Fe" in materiales(mejor)


@reales
def test_real_beta_hematina_no_esta_en_la_biblioteca():
    mejor = analizar(os.path.join(ESPECTROS, "beta-hematina-acuoso-rt.txt"),
                     calibracion=("alfa_fe", os.path.join(ESPECTROS, "Fe221205.txt")))
    _, comps = a.desempaquetar(mejor.x, mejor.tipos)
    assert mejor.veredicto == "no"
    # El doblete estrecho de la β-hematina
    assert any(t == "doblete" and abs(c["is"] - 0.25) < 0.05 and abs(abs(c["qs"]) - 0.74) < 0.05
               for t, c in zip(mejor.tipos, comps))

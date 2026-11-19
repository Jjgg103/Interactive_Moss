# Pruebas del Mod Simple del editor de componentes (editor.py): reglas que ligan parámetros entre
# componentes y acoplamientos del IS (d1) y de ε (e1) al parámetro distribuido, como en Recoil.
#
#   python -m pytest python/tests
#
# Se saltan si Nexus no está instalado. El editor se monta sin el análisis (que necesita un
# espectro real): una fase de hematita con las componentes dadas y unos datos calculados con él.
import io
import os
import sys

import numpy as np
import pytest

CARPETA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
sys.path.insert(0, CARPETA)
import editor as ed  # noqa: E402

nx = pytest.importorskip("nexus")

V = np.linspace(-10, 10, 400)
CUENTAS = 1e6


def componente(**valores):
    p = {"is": 0.3, "qs": 0.8, "campo": 0.0, "theta": 0.0, "beta": 0.0, "iso": 1.0, "eta": 0.0, "ens": 1.0,
         "sigma": 0.0, "espesor": 20.0, "f": 0.8, "d1": 0.0, "e1": 0.0}
    p.update(valores)
    return p


def editor(tipos, estado, fases=None):
    """Un editor con las componentes dadas, todas en una fase de hematita (o una fase por
    componente con fases="propias"), y datos sin ruido calculados con ese mismo estado."""
    e = ed.Editor.__new__(ed.Editor)
    n = len(tipos)
    propias = fases == "propias"
    material = lambda: nx.Material.Template(nx.lib.material.Fe2O3)
    lista = ([{"nombre": f"f{i}", "nexus": "-", "fiable": False, "material": material(), "componentes": [i]}
              for i in range(n)] if propias else
             [{"nombre": "f0", "nexus": "-", "fiable": False, "material": material(), "componentes": list(range(n))}])
    e.base = {"tipos": list(tipos), "fases": lista, "fase_de": {i: i if propias else 0 for i in range(n)},
              "peso": {i: 1.0 if propias else 1.0 / n for i in range(n)}, "velocidad": V, "scaling": CUENTAS,
              "background": 0.0, "fondo": CUENTAS, "parametros": 2,
              "r": {"escala": 1.0, "referencia": 0.0, "temperatura": 300.0}}
    e.estado = [dict(p) for p in estado]
    e.reglas = []
    e.originales = (n, len(lista))
    e.salida = io.StringIO()
    e.y = transmision(e) * CUENTAS
    e.sigma = np.sqrt(e.y)
    return e


def transmision(e):
    import refinar
    capas, _, _ = e.construir()
    return refinar.calcular(capas, V)


def tokens(e):
    return [",".join(f"{c}={p[c]:.10g}" for c in ed.CLAVES) for p in e.estado]


# ---------------------------------------------------------------- Acoplamientos


@pytest.mark.parametrize("tipo, valores, acople", [
    ("doblete_dist", {"qs": 0.8, "sigma": 0.3}, "d1"),
    ("sextete_dist", {"qs": -0.1, "campo": 45.0, "sigma": 3.0}, "d1"),
    ("sextete_dist", {"qs": -0.1, "campo": 45.0, "sigma": 3.0}, "e1"),
])
def test_sitios_discretos_reproducen_la_distribucion_de_nexus(tipo, valores, acople):
    """Con un acoplamiento ínfimo la componente se calcula como sitios discretos: el espectro
    debe ser el de la distribución gaussiana de Nexus."""
    e = editor([tipo], [componente(**valores)])
    nexus = transmision(e)
    e.estado[0][acople] = 1e-15
    assert len(e.construir()[0][0].material.hyperfine_sites) == ed.PUNTOS_DISTRIBUCION
    assert np.abs(transmision(e) - nexus).max() < 1e-10


def test_d1_estrecha_una_linea_del_doblete():
    """Con d1 = 1/2, IS − QS/2 no cambia a lo largo de la distribución: la línea de la izquierda
    queda estrecha y más profunda que la de la derecha (y al revés con d1 = −1/2)."""
    for d1, mas_profunda in ((0.5, "izquierda"), (-0.5, "derecha")):
        e = editor(["doblete_dist"], [componente(qs=1.5, sigma=0.4, d1=d1, espesor=5.0)])
        t = transmision(e)
        izquierda, derecha = t[V < 0.3].min(), t[V > 0.3].min()
        assert (izquierda < derecha) == (mas_profunda == "izquierda")


def test_d1_que_no_admite_el_tipo():
    e = editor(["doblete"], [componente()])
    with pytest.raises(ValueError, match="no tiene d1"):
        e.leer_componentes(["d1=0.2"])
    with pytest.raises(ValueError, match="no tiene e1"):
        editor(["doblete_dist"], [componente(sigma=0.3)]).leer_componentes(["e1=0.01"])


def test_ajuste_recupera_d1_desde_cero():
    e = editor(["doblete_dist"], [componente(qs=1.5, sigma=0.4, d1=0.4)])
    e.estado[0]["d1"] = 0.0
    e.ajustar("0:d1", tokens(e))
    assert e.estado[0]["d1"] == pytest.approx(0.4, abs=5e-3)


def test_ajuste_recupera_e1_y_sigma_del_sextete():
    e = editor(["sextete_dist"], [componente(qs=-0.1, campo=48.0, sigma=2.0, e1=0.01)])
    e.estado[0].update(e1=0.0, sigma=1.5)
    e.ajustar("0:e1,0:sigma", tokens(e))
    assert e.estado[0]["e1"] == pytest.approx(0.01, abs=5e-4)
    assert e.estado[0]["sigma"] == pytest.approx(2.0, abs=0.02)


def test_ajuste_de_sigma_sin_acoplamiento():
    """La anchura de la distribución de Nexus (FWHM, con una igualdad que sigue a σ) se ajusta."""
    e = editor(["doblete_dist"], [componente(qs=1.0, sigma=0.3)])
    e.estado[0]["sigma"] = 0.2
    e.ajustar("0:sigma", tokens(e))
    assert e.estado[0]["sigma"] == pytest.approx(0.3, abs=1e-3)


# ---------------------------------------------------------------- Reglas entre componentes


def test_regla_se_aplica_al_recalcular():
    e = editor(["doblete", "doblete"], [componente(), componente(qs=1.5)])
    e.restringir("1:is=0*1+0.3;1:ens=0*2-0.5", tokens(e))
    assert e.estado[1]["is"] == pytest.approx(0.6)
    assert e.estado[1]["ens"] == pytest.approx(1.5)
    # El valor que manda Java para el ligado no cuenta
    e.calcular(["is=0.5", "is=9"])
    assert e.estado[1]["is"] == pytest.approx(0.8)
    assert "regla=1;is;0;1;0.3" in e.salida.getvalue()


def test_ajuste_con_reglas_mueve_los_ligados():
    """IS₂ = IS₁ + 0.3 y la misma anchura: ajustando IS₁ y la anchura de la 1 se recuperan
    los cuatro valores."""
    e = editor(["doblete", "doblete"], [componente(**{"is": 0.3}), componente(**{"is": 0.6, "qs": 1.5})],
               fases="propias")
    e.estado[0].update({"is": 0.25, "ens": 1.1})
    e.estado[1].update({"is": -0.2, "ens": 0.7})   # los ligados parten de la regla, no de esto
    e.restringir("1:is=0*1+0.3;1:ens=0*1+0", tokens(e))
    e.ajustar("0:is,0:ens", tokens(e))
    e.ajustar("0:is,0:ens", tokens(e))   # el optimizador de Nexus se para antes: otra vuelta, como en la ventana
    assert [p["is"] for p in e.estado] == pytest.approx([0.3, 0.6], abs=2e-3)
    assert [p["ens"] for p in e.estado] == pytest.approx([1.0, 1.0], abs=5e-3)
    assert "error_ajuste=0:is" in e.salida.getvalue()
    with pytest.raises(ValueError, match="ligado"):
        e.ajustar("1:is", tokens(e))


def test_regla_entre_distribuciones_acopladas():
    """σ y d1 de la 2 siguen a los de la 1 (sitios discretos con igualdades sobre ligados)."""
    verdad = [componente(**{"is": 0.3, "qs": 0.7, "sigma": 0.3, "d1": 0.3}),
              componente(**{"is": 1.0, "qs": 2.2, "sigma": 0.3, "d1": 0.3})]
    e = editor(["doblete_dist", "doblete_dist"], verdad, fases="propias")
    for p in e.estado:
        p.update(sigma=0.25, d1=0.1)
    e.restringir("1:sigma=0*1+0;1:d1=0*1+0", tokens(e))
    e.ajustar("0:sigma,0:d1", tokens(e))
    assert [p["sigma"] for p in e.estado] == pytest.approx([0.3, 0.3], abs=2e-3)
    assert [p["d1"] for p in e.estado] == pytest.approx([0.3, 0.3], abs=5e-3)


@pytest.mark.parametrize("reglas, mensaje", [
    ("1:is=0*1", "mal escrita"),
    ("1:is=0*1+0;1:is=0*1+0.1", "dos reglas"),
    ("1:is=0*1+0;0:is=1*1+0", "no puede servir de referencia"),
    ("1:is=0*1+0;2:is=1*1+0", "no puede servir de referencia"),
    ("0:is=0*1+0", "consigo misma"),
    ("1:campo=0*1+0", "no tiene campo"),
    ("1:sigma=0*1+0", "no tiene sigma"),
    ("3:is=0*1+0", "no hay componente 4"),
    ("1:theta=0*1+0", "no se puede ligar"),
])
def test_reglas_invalidas(reglas, mensaje):
    e = editor(["doblete"] * 3, [componente()] * 3)
    e.restringir("2:ens=0*1+0", tokens(e))
    with pytest.raises(ValueError, match=mensaje):
        e.restringir(reglas, tokens(e))
    assert e.reglas == [(2, "ens", 0, 1.0, 0.0)]   # las anteriores siguen


def test_quitar_una_componente_renumera_las_reglas():
    e = editor(["doblete"] * 3, [componente(), componente(**{"is": 0.5}), componente(**{"is": 0.9})],
               fases="propias")
    e.originales = (1, 1)   # la 2 y la 3 son añadidas
    e.restringir("2:ens=0*1+0;2:is=1*1+0.4", tokens(e))
    e.quitar(1, tokens(e))
    assert e.reglas == [(1, "ens", 0, 1.0, 0.0)]
    e.restringir("-", tokens(e)[:2])
    assert e.reglas == []

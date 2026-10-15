# MössbauerSpectrum_template.py
import nexus as nx
import numpy as np
import os

iron = nx.Material.Template(nx.lib.material.Fe)

layer_Fe = nx.Layer(id = "Fe layer",
                    material = iron,
                    thickness = 5000)

site = nx.Hyperfine(
    magnetic_field = __MAGNETIC_FIELD__,
    isotropic = __ISOTROPIC__,
    isomer = __ISOMER_SHIFT__,          # Nota: usa 'isomer', no 'isomer_shift'
    quadrupole = __QUADRUPOLE__,
    quadrupole_alpha = __QUADRUPOLE_ALPHA__,
    quadrupole_beta = __QUADRUPOLE_BETA__,
    quadrupole_gamma = __QUADRUPOLE_GAMMA__,
    quadrupole_asymmetry = __QUADRUPOLE_ASYMMETRY__,
    broadening = __BROADENING__,
    lamb_moessbauer = __LAMB_MOESSBAUER__,
    weight = 1.0
)


iron.hyperfine_sites = [site]

sample = nx.Sample(layers = [layer_Fe])
sample = nx.ForwardSample(layers = [layer_Fe])

beam = nx.Beam(polarization = 0)

exp = nx.Experiment(beam = beam,
                    objects = [sample],
                    isotope = nx.lib.moessbauer.null)   # <-- se reemplazará por el isótopo elegido

velocities = np.linspace(-10, 10, 512)

moessbauer_spectrum = nx.MoessbauerSpectrum(experiment = exp,
                                            velocity = velocities,
                                            id  = "my first spectrum")

intensity = moessbauer_spectrum.Calculate()

datos = np.column_stack((velocities, intensity))
# Se guarda junto a este script, que es donde lo lee la interfaz Java
np.savetxt(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'Spectrum.txt'), datos, fmt='%f', header='Voltaje, Intensidad', comments='')
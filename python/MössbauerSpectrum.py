# MössbauerSpectrum_template.py
import nexus as nx
import numpy as np
import os

iron = nx.Material.Template(nx.lib.material.Fe2O3)

layer_Fe = nx.Layer(id = "Fe layer",
                    material = iron,
                    thickness = 5000)

site = nx.Hyperfine(
    magnetic_field = 10.0,
    isotropic = True,
    isomer = 0.0,          # Nota: usa 'isomer', no 'isomer_shift'
    quadrupole = 0.8,
    quadrupole_alpha = 0.0,
    quadrupole_beta = 0.0,
    quadrupole_gamma = 0.0,
    quadrupole_asymmetry = 0.0,
    broadening = 1.0,
    lamb_moessbauer = 0.75,
    weight = 1.0
)


iron.hyperfine_sites = [site]

sample = nx.Sample(layers = [layer_Fe])
sample = nx.ForwardSample(layers = [layer_Fe])

beam = nx.Beam(polarization = 0)

exp = nx.Experiment(beam = beam,
                    objects = [sample],
                    isotope = nx.lib.moessbauer.Fe57)   # <-- se reemplazará por el isótopo elegido

velocities = np.linspace(-10, 10, 512)

moessbauer_spectrum = nx.MoessbauerSpectrum(experiment = exp,
                                            velocity = velocities,
                                            id  = "my first spectrum")

intensity = moessbauer_spectrum.Calculate()

datos = np.column_stack((velocities, intensity))
# Se guarda junto a este script, que es donde lo lee la interfaz Java
np.savetxt(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'Spectrum.txt'), datos, fmt='%f', header='Voltaje, Intensidad', comments='')
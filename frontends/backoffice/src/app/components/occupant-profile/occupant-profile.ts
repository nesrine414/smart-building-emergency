
import { Component, OnInit } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';

import { OccupantProfile } from '../../models/occupant-profile.model';
import { OccupantProfileService } from '../../services/occupant-profile.service';
import { PushService } from '../../services/push.service';

@Component({
  selector: 'app-occupant-profile',
  standalone: true,
  imports: [CommonModule, FormsModule],
  templateUrl: './occupant-profile.html',
  styleUrl: './occupant-profile.scss'
})
export class OccupantProfileComponent implements OnInit {

  profile: OccupantProfile = {
    id: 'occupant-1',
    name: '',
    buildingId: '',
    floorId: '',
    roomId: ''
  };

  message = '';
  pushMessage = '';
  pushLoading = false;
  pushEnabled = false;

  /** Clé VAPID du serveur renouvelée : alertes à réactiver (jamais de désactivation silencieuse). */
  readonly pushReactivation;

  constructor(
    private occupantProfileService: OccupantProfileService,
    private pushService: PushService
  ) {
    this.pushReactivation = this.pushService.reactivationRequired;
  }

  ngOnInit(): void {
    const savedProfile = this.occupantProfileService.getProfile();

    if (savedProfile) {
      this.profile = savedProfile;
    }
  }

  saveProfile(): void {
    if (
      !this.profile.name.trim() ||
      !this.profile.buildingId.trim() ||
      !this.profile.floorId.trim() ||
      !this.profile.roomId.trim()
    ) {
      this.message = 'Please fill in all fields.';
      return;
    }

    this.occupantProfileService.saveProfile(this.profile);
    this.message = 'Profile saved successfully.';
  }

  async sendTestNotification(): Promise<void> {
    this.pushLoading = true;
    this.pushMessage = '';
    try {
      await this.pushService.sendTestNotification();
      this.pushMessage = 'Test notification sent by the server: it should appear within a few seconds.';
    } catch (error) {
      const status = (error as { status?: number })?.status;
      this.pushMessage = status === 404
        ? 'Subscription unknown to the server: enable the alerts again.'
        : error instanceof Error ? error.message : `Could not send${status ? ` (HTTP ${status})` : ''}.`;
    } finally {
      this.pushLoading = false;
    }
  }

  async enablePushNotifications(): Promise<void> {
    this.pushLoading = true;
    this.pushMessage = '';

    try {
      await this.pushService.enableNotifications();
      this.pushEnabled = true;
      this.pushMessage = 'Notifications enabled successfully!';
    } catch (error) {
      console.error('Erreur notifications Push :', error);
      this.pushMessage =
        error instanceof Error
          ? error.message
          : 'Could not enable notifications.';
    } finally {
      this.pushLoading = false;
    }
  }
}
